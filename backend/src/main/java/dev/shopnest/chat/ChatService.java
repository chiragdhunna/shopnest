package dev.shopnest.chat;

import dev.shopnest.auth.Customer;
import dev.shopnest.chat.IntentClient.Intent;
import dev.shopnest.common.ApiException;
import dev.shopnest.common.Audit;
import dev.shopnest.common.Hashes;
import dev.shopnest.common.Money;
import dev.shopnest.common.RateLimiter;
import dev.shopnest.common.Tx;
import dev.shopnest.refund.ApproverHours;
import dev.shopnest.refund.Eligibility.Verdict;
import dev.shopnest.refund.PolicyRegistry;
import dev.shopnest.refund.PolicyRegistry.Section;
import dev.shopnest.refund.Reason;
import dev.shopnest.refund.RefundService;
import dev.shopnest.refund.RefundService.Quote;
import dev.shopnest.refund.RefundViews;
import dev.shopnest.refund.RefundViews.RefundView;
import dev.shopnest.store.OrderService;
import dev.shopnest.store.OrderViews;
import dev.shopnest.store.OrderViews.OrderView;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * One chat turn. The model only names an intent. This class owns state, facts, amounts and wording.
 *
 * <p>It can offer a quote. It has no code path that confirms one, votes on one or sends one: the
 * customer's click on the card goes to a different endpoint.
 */
@Service
@Profile("api")
public class ChatService {
  private static final int MAX_BYTES = 4096;
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

  private final JdbcClient db;
  private final Tx tx;
  private final IntentClient intents;
  private final Templates templates;
  private final OrderViews orders;
  private final OrderService orderService;
  private final RefundService refunds;
  private final RefundViews refundViews;
  private final PolicyRegistry policies;
  private final Audit audit;
  private final RateLimiter turns = new RateLimiter(40, Duration.ofMinutes(1));

  ChatService(
      JdbcClient db, Tx tx, IntentClient intents, Templates templates, OrderViews orders, OrderService orderService,
      RefundService refunds, RefundViews refundViews, PolicyRegistry policies, Audit audit) {
    this.db = db;
    this.tx = tx;
    this.intents = intents;
    this.templates = templates;
    this.orders = orders;
    this.orderService = orderService;
    this.refunds = refunds;
    this.refundViews = refundViews;
    this.policies = policies;
    this.audit = audit;
  }

  /** A button press. It can choose and ask, but there is deliberately no CONFIRM type. */
  public record Action(String type, String orderId, List<Long> unitIds, Reason reason, String amount, String topic) {}

  public record Turn(String conversationId, String text, Action action) {}

  public record OrderChoice(String id, String status, String items, OffsetDateTime placedAt) {}

  public record UnitChoice(long id, String title, String art, long leftPaise) {}

  public sealed interface Block {
    record Text(String type, String text) implements Block {}

    record Menu(String type) implements Block {}

    record OrderCard(String type, OrderView order) implements Block {}

    record OrderPicker(String type, String purpose, List<OrderChoice> orders) implements Block {}

    record RefundForm(String type, String orderId, List<UnitChoice> units, boolean cancelled) implements Block {}

    record QuoteCard(String type, Quote quote) implements Block {}

    record InspectionOffer(String type, String orderId, List<Long> unitIds, Reason reason) implements Block {}

    record Policy(String type, String ref, String title, String excerpt, String version) implements Block {}

    record RefundCard(String type, RefundView refund) implements Block {}

    record Case(String type, String id) implements Block {}

    record HumanOffer(String type) implements Block {}
  }

  public record Reply(String conversationId, String language, List<Block> blocks) {}

  private record Conversation(String id, String locale, int unclear) {}

  public Reply turn(Customer customer, Turn turn) {
    turns.check("chat:" + customer.id());
    Conversation chat = conversation(customer, turn.conversationId());
    List<Block> blocks = new ArrayList<>();
    String language = chat.locale();
    boolean unclear = false;

    if (turn.action() != null) {
      act(customer, turn.action(), language, blocks);
    } else if (turn.text() == null || turn.text().isBlank()) {
      blocks.add(text("greeting", language, customer.name().split(" ")[0]));
      blocks.add(new Block.Menu("menu"));
    } else if (turn.text().getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
      blocks.add(text("too_long", language));
    } else {
      Redactor.Clean clean = Redactor.clean(turn.text());
      Intent intent = intents.classify(clean.text(), language);
      language = intent.language();
      unclear = intent.intent().equals("clarify") && intent.flag().equals("none");
      audit.append("customer:" + customer.id(), "chat_turn", intent.intent(), null, Map.of("flag", intent.flag(), "topic", intent.topic()));
      route(customer, intent, clean.orderIds(), language, blocks);
      if (unclear && chat.unclear() >= 1) {
        blocks.add(new Block.HumanOffer("human"));
      }
    }
    db.sql("UPDATE conversation SET locale = ?, unclear = ?, updated_at = now() WHERE id = ?")
        .params(language, unclear ? chat.unclear() + 1 : 0, chat.id()).update();
    return new Reply(chat.id(), language, blocks);
  }

  private void route(Customer customer, Intent intent, Set<String> orderIds, String language, List<Block> blocks) {
    // Safety flags win over whatever else the message seems to want.
    switch (intent.flag()) {
      case "abuse" -> {
        handoff(customer, "ABUSE", orderIds, language, blocks);
        return;
      }
      case "distress" -> {
        handoff(customer, "DISTRESS", orderIds, language, blocks);
        return;
      }
      case "human" -> {
        handoff(customer, "CUSTOMER_ASKED", orderIds, language, blocks);
        return;
      }
      default -> {}
    }
    // Two different order ids in one message are never guessed between.
    String orderId = orderIds.size() == 1 ? orderIds.iterator().next() : null;
    switch (intent.intent()) {
      case "status" -> status(customer, orderId, language, blocks);
      case "refund" -> refund(customer, orderId, language, blocks);
      case "check_request" -> requests(customer, language, blocks);
      case "policy" -> policy(intent.topic(), language, blocks);
      case "handoff" -> handoff(customer, "CUSTOMER_ASKED", orderIds, language, blocks);
      case "unsupported" -> {
        blocks.add(text("unsupported", language));
        blocks.add(new Block.Menu("menu"));
      }
      default -> {
        blocks.add(text("unclear", language));
        blocks.add(new Block.Menu("menu"));
      }
    }
  }

  private void act(Customer customer, Action action, String language, List<Block> blocks) {
    switch (String.valueOf(action.type())) {
      case "MENU" -> {
        blocks.add(text("menu", language));
        blocks.add(new Block.Menu("menu"));
      }
      case "STATUS" -> status(customer, action.orderId(), language, blocks);
      case "REFUND" -> refund(customer, action.orderId(), language, blocks);
      case "REQUESTS" -> requests(customer, language, blocks);
      case "POLICY" -> policy(String.valueOf(action.topic()), language, blocks);
      case "HUMAN" -> handoff(customer, "CUSTOMER_ASKED", Set.of(), language, blocks);
      case "QUOTE" -> quote(customer, action, language, blocks);
      case "INSPECT" -> {
        orderService.openReturn(customer, action.orderId(), action.unitIds(), action.reason());
        blocks.add(text("inspection_opened", language));
      }
      default -> throw ApiException.badRequest("INVALID_REQUEST", "That request was not understood");
    }
  }

  private void status(Customer customer, String orderId, String language, List<Block> blocks) {
    if (orderId == null) {
      pick(customer, "STATUS", "pick_status", language, blocks);
      return;
    }
    Optional<OrderView> found = orders.find(customer.id(), orderId);
    if (found.isEmpty()) {
      pick(customer, "STATUS", "order_not_found", language, blocks);
      return;
    }
    OrderView order = found.get();
    OffsetDateTime when = switch (order.status()) {
      case "SHIPPED" -> order.shippedAt();
      case "DELIVERED" -> order.deliveredAt();
      case "CANCELLED" -> order.cancelledAt();
      default -> order.placedAt();
    };
    blocks.add(text("status_" + order.status(), language, order.id(), when.atZoneSameInstant(ApproverHours.IST).format(DAY)));
    blocks.add(new Block.OrderCard("order", order));
  }

  private void refund(Customer customer, String orderId, String language, List<Block> blocks) {
    if (orderId == null) {
      pick(customer, "REFUND", "pick_refund", language, blocks);
      return;
    }
    Optional<OrderView> found = orders.find(customer.id(), orderId);
    if (found.isEmpty()) {
      pick(customer, "REFUND", "order_not_found", language, blocks);
      return;
    }
    OrderView order = found.get();
    Optional<RefundView> live = order.refunds().stream().filter(r -> r.state().live()).findFirst();
    if (live.isPresent()) {
      blocks.add(text("already_active", language));
      blocks.add(new Block.RefundCard("refund", live.get()));
      return;
    }
    switch (order.status()) {
      case "PENDING_PAYMENT" -> blocks.add(text("status_PENDING_PAYMENT", language, order.id()));
      case "PAID" -> blocks.add(text("refund_not_shipped", language, order.id()));
      case "SHIPPED" -> blocks.add(text("refund_in_transit", language, order.id()));
      default -> {
        blocks.add(text("refund_form", language, order.id()));
        List<UnitChoice> units = order.units().stream()
            .map(u -> new UnitChoice(u.id(), u.title(), u.art(), u.netPaise() - u.refundedPaise() - u.heldPaise())).toList();
        blocks.add(new Block.RefundForm("refundForm", order.id(), units, order.status().equals("CANCELLED")));
      }
    }
  }

  private void quote(Customer customer, Action action, String language, List<Block> blocks) {
    if (action.orderId() == null || action.unitIds() == null || action.reason() == null) {
      throw ApiException.badRequest("INVALID_REQUEST", "Choose the items and what went wrong");
    }
    Long requested = action.amount() == null || action.amount().isEmpty() ? null : Money.parseRupees(action.amount());
    RefundService.QuoteResult result = refunds.quote(customer, action.orderId(), action.unitIds(), action.reason(), requested);
    if (result instanceof RefundService.Offered offered) {
      blocks.add(text("quote", language));
      blocks.add(new Block.QuoteCard("quote", offered.quote()));
      policy(offered.quote().reason() == Reason.DAMAGED ? "damaged" : "refunds", language, blocks);
    } else if (result instanceof RefundService.AlreadyActive active) {
      blocks.add(text("already_active", language));
      blocks.add(new Block.RefundCard("refund", active.refund()));
    } else if (result instanceof RefundService.TooMuch tooMuch) {
      blocks.add(text("too_much", language, Money.format(tooMuch.maximumPaise())));
    } else if (result instanceof RefundService.NothingLeft) {
      blocks.add(text("nothing_left", language));
    } else if (result instanceof RefundService.NotEligible blocked) {
      explain(customer, action, blocked, language, blocks);
    }
  }

  private void explain(Customer customer, Action action, RefundService.NotEligible blocked, String language, List<Block> blocks) {
    Set<Verdict> verdicts = new java.util.TreeSet<>(blocked.verdicts().values());
    for (Verdict verdict : verdicts) {
      blocks.add(text("verdict_" + verdict, language));
    }
    if (verdicts.contains(Verdict.NEEDS_INSPECTION)) {
      List<Long> units = blocked.verdicts().entrySet().stream().filter(e -> e.getValue() == Verdict.NEEDS_INSPECTION)
          .map(Map.Entry::getKey).toList();
      blocks.add(new Block.InspectionOffer("inspection", action.orderId(), units, action.reason()));
    }
    if (verdicts.contains(Verdict.WINDOW_CLOSED)) {
      policy("returns", language, blocks);
    }
    if (verdicts.contains(Verdict.LICENCE_ACTIVATED)) {
      policy("digital", language, blocks);
    }
    if (!verdicts.equals(Set.of(Verdict.NEEDS_INSPECTION))) {
      blocks.add(new Block.HumanOffer("human"));
    }
  }

  private void requests(Customer customer, String language, List<Block> blocks) {
    List<RefundView> recent = refundViews.recent(customer.id(), 3);
    blocks.add(text(recent.isEmpty() ? "no_requests" : "requests", language));
    recent.forEach(refund -> blocks.add(new Block.RefundCard("refund", refund)));
  }

  private void policy(String topic, String language, List<Block> blocks) {
    String key = topic.equals("none") ? "REFUNDS" : topic.toUpperCase(Locale.ROOT);
    Optional<Section> section;
    try {
      section = policies.section(key, language);
    } catch (PolicyRegistry.UntrustedPolicy e) {
      section = Optional.empty();
    }
    if (section.isEmpty()) {
      blocks.add(text("policy_missing", language));
      blocks.add(new Block.HumanOffer("human"));
      return;
    }
    Section s = section.get();
    blocks.add(new Block.Policy("policy", s.sectionRef(), s.title(), s.excerpt(), s.bundleVersion()));
  }

  /** The case is saved before the customer is told about it. The summary holds verified facts only. */
  private void handoff(Customer customer, String kind, Set<String> orderIds, String language, List<Block> blocks) {
    String orderId = orderIds.size() == 1
        ? orders.find(customer.id(), orderIds.iterator().next()).map(OrderView::id).orElse(null) : null;
    String summary = "Language: " + language + " | order: " + (orderId == null ? "not chosen" : orderId) + " | no payment made from chat";
    String caseId = tx.run(() -> {
      db.sql("INSERT INTO support_case (id, customer_id, kind, order_id, summary)"
              + " VALUES ('C' || nextval('case_number'), ?, ?, ?, ?) ON CONFLICT DO NOTHING")
          .params(customer.id(), kind, orderId, summary).update();
      String id = db.sql("SELECT id FROM support_case WHERE customer_id = ? AND kind = ? AND order_id IS NOT DISTINCT FROM ?"
              + " AND refund_id IS NULL AND state = 'OPEN'")
          .params(customer.id(), kind, orderId).query(String.class).single();
      audit.append("customer:" + customer.id(), "handoff", kind, id, Map.of());
      return id;
    });
    blocks.add(text("handoff_" + kind, language));
    blocks.add(new Block.Case("case", caseId));
  }

  private void pick(Customer customer, String purpose, String message, String language, List<Block> blocks) {
    List<OrderChoice> choices = orders.list(customer.id(), 8).stream()
        .map(o -> new OrderChoice(o.id(), o.status(), String.join(", ", o.units().stream().map(OrderViews.Unit::title).distinct().toList()), o.placedAt()))
        .toList();
    if (choices.isEmpty()) {
      blocks.add(text("no_orders", language));
      return;
    }
    blocks.add(text(message, language));
    blocks.add(new Block.OrderPicker("orderPicker", purpose, choices));
  }

  private Conversation conversation(Customer customer, String id) {
    if (id != null) {
      Optional<Conversation> known = db.sql("SELECT id, locale, unclear FROM conversation WHERE id = ? AND customer_id = ?")
          .params(id, customer.id()).query(Conversation.class).optional();
      if (known.isPresent()) {
        return known.get();
      }
    }
    String fresh = Hashes.randomToken().substring(0, 22);
    db.sql("INSERT INTO conversation (id, customer_id) VALUES (?, ?)").params(fresh, customer.id()).update();
    return new Conversation(fresh, "en", 0);
  }

  private Block text(String key, String language, String... values) {
    return new Block.Text("text", templates.say(key, language, values));
  }
}
