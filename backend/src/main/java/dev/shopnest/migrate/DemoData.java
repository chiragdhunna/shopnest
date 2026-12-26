package dev.shopnest.migrate;

import dev.shopnest.common.Audit;
import dev.shopnest.common.Hashes;
import dev.shopnest.common.Money;
import dev.shopnest.refund.PolicyRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loads invented demo data into an empty database. Dates are relative to today, so the return
 * window cases always behave the same way.
 */
@Component
@Profile("migrate")
public class DemoData implements CommandLineRunner {
  private static final Logger log = LoggerFactory.getLogger(DemoData.class);

  private final JdbcClient db;
  private final TransactionTemplate tx;
  private final PolicyRegistry policies;
  private final Audit audit;
  private final String password;
  private final String totpSeed;

  private final Map<String, Long> customers = new HashMap<>();
  private final Map<String, JsonNode> products = new HashMap<>();
  private int refundNumber = 1;

  public DemoData(
      JdbcClient db, TransactionTemplate tx, PolicyRegistry policies, Audit audit,
      @Value("${shopnest.demo-password}") String password,
      @Value("${shopnest.demo-totp-seed}") String totpSeed) {
    this.db = db;
    this.tx = tx;
    this.policies = policies;
    this.audit = audit;
    this.password = password;
    this.totpSeed = totpSeed;
  }

  /** scripts/dev.py derives the same secret to print a sign-in code. */
  public static String totpSecret(String seed, String username) {
    return Hashes.hmacSha256(seed, username).substring(0, 40);
  }

  @Override
  public void run(String... args) throws IOException {
    if (db.sql("SELECT count(*) FROM product").query(Integer.class).single() > 0) {
      log.info("Demo data already loaded");
      return;
    }
    JsonNode store = read("demo/store.json");
    JsonNode policy = read("demo/policy.json");
    tx.executeWithoutResult(status -> load(store, policy));
    log.info("Loaded {} products, {} customers and {} orders", store.get("products").size(), store.get("customers").size(),
        store.get("orders").size());
  }

  private static JsonNode read(String path) throws IOException {
    try (InputStream in = new ClassPathResource(path).getInputStream()) {
      return JsonMapper.builder().build().readTree(in);
    }
  }

  private void load(JsonNode store, JsonNode policy) {
    String hash = new BCryptPasswordEncoder().encode(password);
    loadPolicy(policy);
    for (JsonNode p : store.get("products")) {
      products.put(text(p, "sku"), p);
      db.sql("INSERT INTO product (sku, title, description, category, sku_class, price_paise, stock, art) VALUES (?, ?, ?, ?, ?, ?, 50, ?)")
          .params(text(p, "sku"), text(p, "title"), text(p, "description"), text(p, "category"), skuClass(p), paise(p, "price"), text(p, "art"))
          .update();
    }
    for (JsonNode c : store.get("coupons")) {
      db.sql("INSERT INTO coupon (code, description, discount_paise, min_gross_paise) VALUES (?, ?, ?, ?)")
          .params(text(c, "code"), text(c, "description"), paise(c, "discount"), paise(c, "minimum")).update();
    }
    for (JsonNode s : store.get("staff")) {
      db.sql("INSERT INTO staff (username, name, role, password_hash, totp_secret) VALUES (?, ?, ?, ?, ?)")
          .params(text(s, "username"), text(s, "name"), text(s, "role"), hash, totpSecret(totpSeed, text(s, "username"))).update();
    }
    for (JsonNode c : store.get("customers")) {
      customers.put(text(c, "email"),
          db.sql("INSERT INTO customer (email, name, phone, password_hash) VALUES (?, ?, ?, ?) RETURNING id")
              .params(text(c, "email"), text(c, "name"), text(c, "phone"), hash).query(Long.class).single());
    }
    // History includes refunds that already finished, which the state machine rightly refuses to
    // create from scratch. Only the schema owner can switch the guard off, and only in here.
    db.sql("ALTER TABLE refund DISABLE TRIGGER guard_refund").update();
    for (JsonNode o : store.get("orders")) {
      loadOrder(o);
    }
    db.sql("ALTER TABLE refund ENABLE TRIGGER guard_refund").update();
    audit.append("system", "load_demo_data", "LOADED", null, Map.of("orders", store.get("orders").size()));
  }

  private void loadPolicy(JsonNode p) {
    String version = text(p, "version");
    db.sql("INSERT INTO policy_bundle (version, state, direct_paise, cap_paise, two_vote_paise, window_seconds, return_days, activated_at)"
            + " VALUES (?, 'ACTIVE', ?, ?, ?, ?, ?, now())")
        .params(version, paise(p, "direct"), paise(p, "cap"), paise(p, "twoVote"), p.get("windowSeconds").intValue(), p.get("returnDays").intValue())
        .update();
    for (JsonNode s : p.get("sections")) {
      for (String locale : List.of("en", "hi", "hinglish")) {
        db.sql("INSERT INTO policy_section (bundle_version, topic, locale, section_ref, title, excerpt) VALUES (?, ?, ?, ?, ?, ?)")
            .params(version, text(s, "topic"), locale, text(s, "ref"), s.get(locale).get(0).stringValue(), s.get(locale).get(1).stringValue())
            .update();
      }
    }
    db.sql("UPDATE policy_bundle SET signature = ? WHERE version = ?").params(policies.sign(policies.find(version)), version).update();
  }

  private void loadOrder(JsonNode o) {
    String id = text(o, "id");
    long customer = customers.get(text(o, "customer"));
    String status = text(o, "status");
    List<JsonNode> items = new ArrayList<>();
    o.get("items").forEach(sku -> items.add(products.get(sku.stringValue())));
    long gross = items.stream().mapToLong(i -> paise(i, "price")).sum();
    long discount = o.has("discount") ? paise(o, "discount") : 0;
    long freight = o.has("freight") ? paise(o, "freight") : 0;
    long paid = gross - discount + freight;
    double placed = o.get("placed").doubleValue();
    double delivered = o.has("delivered") ? o.get("delivered").doubleValue() : 0;
    db.sql("""
        INSERT INTO orders (id, customer_id, checkout_key, status, gross_paise, discount_paise, freight_paise, paid_paise, ship_to,
                            note, dispute_open, placed_at, shipped_at, delivered_at, cancelled_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'Demo address, Pune', ?, ?, now() - ? * interval '1 day',
                CASE WHEN ? THEN now() - ? * interval '1 day' END, CASE WHEN ? THEN now() - ? * interval '1 day' END,
                CASE WHEN ? THEN now() - ? * interval '1 day' END)
        """)
        .params(id, customer, "demo-" + id, status, gross, discount, freight, paid, o.has("note") ? text(o, "note") : null,
            o.has("dispute"), placed, status.equals("SHIPPED") || status.equals("DELIVERED"), Math.max(placed - 1, delivered),
            status.equals("DELIVERED"), delivered, status.equals("CANCELLED"), placed / 2)
        .update();
    List<Long> shares = Money.allocate(discount, items.stream().map(i -> paise(i, "price")).toList());
    List<Long> units = new ArrayList<>();
    List<Long> nets = new ArrayList<>();
    for (int i = 0; i < items.size(); i++) {
      JsonNode item = items.get(i);
      long net = paise(item, "price") - shares.get(i);
      nets.add(net);
      units.add(db.sql("INSERT INTO order_unit (order_id, sku, title, sku_class, art, gross_paise, net_paise) VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id")
          .params(id, text(item, "sku"), text(item, "title"), skuClass(item), text(item, "art"), paise(item, "price"), net)
          .query(Long.class).single());
    }
    String payment = "pay_demo_" + id;
    db.sql("INSERT INTO capture (payment_id, order_id, amount_paise) VALUES (?, ?, ?)").params(payment, id, paid).update();
    db.sql("INSERT INTO gateway.payment (id, merchant_ref, amount_paise) VALUES (?, ?, ?)").params(payment, id, paid).update();
    if (o.has("activated")) {
      o.get("activated").forEach(i -> db.sql("UPDATE order_unit SET activated_at = now() - interval '1 day' WHERE id = ?")
          .param(units.get(i.intValue())).update());
    }
    Map<Integer, String> reasons = new HashMap<>();
    if (o.has("returns")) {
      for (JsonNode r : o.get("returns")) {
        reasons.put(r.get("item").intValue(), text(r, "reason"));
        db.sql("INSERT INTO return_case (order_id, unit_id, reason, state, opened_at, decided_at)"
                + " VALUES (?, ?, ?, ?, now() - ? * interval '1 day', now() - ? * interval '1 day')")
            .params(id, units.get(r.get("item").intValue()), text(r, "reason"), text(r, "state"), delivered * 0.8, delivered * 0.5).update();
      }
    }
    if (o.has("refunds")) {
      for (JsonNode r : o.get("refunds")) {
        int item = r.get("item").intValue();
        long amount = paise(r, "amount");
        String refund = refund(id, customer, payment, reasons.getOrDefault(item, "DAMAGED"), units.get(item), amount, "AUTO", "SUCCESS",
            r.get("daysAgo").doubleValue());
        db.sql("INSERT INTO auto_debit (refund_id, customer_id, amount_paise, authorized_at) VALUES (?, ?, ?, now() - ? * interval '1 day')")
            .params(refund, customer, amount, r.get("daysAgo").doubleValue()).update();
        db.sql("UPDATE order_unit SET refunded_paise = refunded_paise + ? WHERE id = ?").params(amount, units.get(item)).update();
        db.sql("UPDATE capture SET refunded_paise = refunded_paise + ? WHERE payment_id = ?").params(amount, payment).update();
        db.sql("INSERT INTO gateway.refund (id, merchant_ref, payment_id, amount_paise, state) VALUES (?, ?, ?, ?, 'SUCCESS')")
            .params("rfnd_demo_" + refund, refund, payment, amount).update();
      }
    }
    if (o.has("ticket")) {
      loadTicket(id, customer, payment, reasons.get(0), units.get(0), nets.get(0), text(o, "ticket").equals("PENDING"));
    }
  }

  private void loadTicket(String order, long customer, String payment, String reason, long unit, long amount, boolean pending) {
    String refund = refund(order, customer, payment, reason, unit, amount, "REVIEW", pending ? "AWAIT_REVIEW" : "CANCELLED", 0.05);
    int votes = amount > 1_000_000 ? 2 : 1;
    String ticket = "T" + db.sql("SELECT nextval('ticket_number')").query(Long.class).single();
    db.sql("INSERT INTO ticket (id, refund_id, state, required_votes, digest, expires_at) SELECT ?, id, ?, ?, digest, now() + interval '71 hours'"
            + " FROM refund WHERE id = ?")
        .params(ticket, pending ? "PENDING" : "REJECTED", votes, refund).update();
    db.sql("INSERT INTO ticket_assignee (ticket_id, staff_id) SELECT ?, id FROM staff WHERE role = 'APPROVER' ORDER BY id LIMIT ?")
        .params(ticket, votes).update();
    if (pending) {
      db.sql("UPDATE order_unit SET held_paise = ? WHERE id = ?").params(amount, unit).update();
      db.sql("UPDATE capture SET held_paise = ? WHERE payment_id = ?").params(amount, payment).update();
    } else {
      db.sql("INSERT INTO vote (ticket_id, staff_id, decision, digest) SELECT ?, a.staff_id, 'REJECT', t.digest FROM ticket_assignee a"
          + " JOIN ticket t ON t.id = a.ticket_id WHERE t.id = ?").params(ticket, ticket).update();
    }
  }

  private String refund(String order, long customer, String payment, String reason, long unit, long amount, String route, String state, double daysAgo) {
    String id = "R" + (900 + refundNumber++);
    String digest = Hashes.sha256("demo|" + id + "|" + order + "|" + amount);
    db.sql("INSERT INTO quote (id, customer_id, order_id, reason, amount_paise, digest, policy_epoch, session_hash, nonce_hash, expires_at,"
            + " consumed_at) VALUES (?, ?, ?, ?, ?, ?, 1, 'demo', 'demo', now(), now())")
        .params("Qdemo" + id, customer, order, reason, amount, digest).update();
    db.sql("INSERT INTO refund (id, quote_id, customer_id, order_id, payment_id, reason, amount_paise, route, route_reason, state,"
            + " idempotency_key, digest, policy_epoch, provider_ref, close_reason, created_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, now() - ? * interval '1 day')")
        .params(id, "Qdemo" + id, customer, order, payment, reason, amount, route, route.equals("AUTO") ? "WITHIN_LIMITS" : "ABOVE_DIRECT_LIMIT",
            state, "Kdemo" + id, digest, state.equals("SUCCESS") ? "rfnd_demo_" + id : null, state.equals("CANCELLED") ? "REJECTED" : null, daysAgo)
        .update();
    db.sql("INSERT INTO refund_line (refund_id, unit_id, amount_paise) VALUES (?, ?, ?)").params(id, unit, amount).update();
    return id;
  }

  private static String text(JsonNode node, String key) {
    return node.get(key).stringValue();
  }

  private static long paise(JsonNode node, String key) {
    return node.get(key).longValue() * 100;
  }

  private static String skuClass(JsonNode product) {
    return product.has("digital") ? "DIGITAL" : "PHYSICAL";
  }
}
