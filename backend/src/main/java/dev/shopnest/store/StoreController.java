package dev.shopnest.store;

import dev.shopnest.auth.Customer;
import dev.shopnest.common.ApiException;
import dev.shopnest.refund.Reason;
import dev.shopnest.store.OrderService.Item;
import dev.shopnest.store.OrderService.Totals;
import dev.shopnest.store.OrderViews.OrderView;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("api")
class StoreController {
  private final JdbcClient db;
  private final OrderService orders;
  private final OrderViews views;

  StoreController(JdbcClient db, OrderService orders, OrderViews views) {
    this.db = db;
    this.orders = orders;
    this.views = views;
  }

  record Product(
      long id, String sku, String title, String description, String category, String skuClass, long pricePaise, int stock, String art) {}

  record Cart(List<Item> items, String coupon) {}

  record Checkout(List<Item> items, String coupon, String shipTo, String note, String key) {}

  record Return(List<Long> unitIds, Reason reason) {}

  @GetMapping("/api/products")
  List<Product> products() {
    return db.sql("SELECT id, sku, title, description, category, sku_class, price_paise, stock, art FROM product ORDER BY id")
        .query(Product.class).list();
  }

  @PostMapping("/api/cart/price")
  Totals price(@RequestBody Cart cart) {
    return orders.price(cart.items(), cart.coupon());
  }

  @PostMapping("/api/orders")
  OrderView checkout(@AuthenticationPrincipal Customer customer, @RequestBody Checkout body) {
    String id = orders.checkout(customer, body.items(), body.coupon(), body.shipTo(), body.note(), body.key());
    return order(customer, id);
  }

  @GetMapping("/api/orders")
  List<OrderView> list(@AuthenticationPrincipal Customer customer) {
    return views.list(customer.id(), 50);
  }

  @GetMapping("/api/orders/{id}")
  OrderView order(@AuthenticationPrincipal Customer customer, @PathVariable String id) {
    return views.find(customer.id(), id).orElseThrow(ApiException::notFound);
  }

  @PostMapping("/api/orders/{id}/pay")
  OrderView pay(@AuthenticationPrincipal Customer customer, @PathVariable String id) {
    orders.pay(customer, id);
    return order(customer, id);
  }

  @PostMapping("/api/orders/{id}/cancel")
  OrderView cancel(@AuthenticationPrincipal Customer customer, @PathVariable String id) {
    orders.cancel(customer, id);
    return order(customer, id);
  }

  @PostMapping("/api/orders/{id}/units/{unitId}/activate")
  OrderView activate(@AuthenticationPrincipal Customer customer, @PathVariable String id, @PathVariable long unitId) {
    orders.activate(customer, id, unitId);
    return order(customer, id);
  }

  @PostMapping("/api/orders/{id}/returns")
  OrderView openReturn(@AuthenticationPrincipal Customer customer, @PathVariable String id, @RequestBody Return body) {
    orders.openReturn(customer, id, body.unitIds(), body.reason());
    return order(customer, id);
  }
}
