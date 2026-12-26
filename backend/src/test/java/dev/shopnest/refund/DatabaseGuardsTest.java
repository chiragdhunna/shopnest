package dev.shopnest.refund;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.shopnest.auth.Customer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Assumes the api process is fully compromised and runs SQL directly with its credentials. */
class DatabaseGuardsTest {
  private static Shop shop;
  private static JdbcClient api;
  private static String ready;
  private static String waiting;

  @BeforeAll
  static void open() throws Exception {
    shop = new Shop();
    api = shop.base.api.db;
    Customer meera = shop.base.customer("meera@example.com");
    Customer zoya = shop.base.customer("zoya@example.com");
    ready = shop.confirm(meera, shop.quote(meera, "SN-10489", Reason.CHANGED_MIND, 0)).id();
    waiting = shop.confirm(zoya, shop.quote(zoya, "SN-10490", Reason.CHANGED_MIND, 0)).id();
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "SELECT note FROM orders",
    "SELECT * FROM orders",
    "UPDATE order_unit SET net_paise = 99999999",
    "UPDATE order_unit SET refunded_paise = 0",
    "UPDATE capture SET amount_paise = 99999999",
    "DELETE FROM auto_debit",
    "UPDATE auto_debit SET amount_paise = 1",
    "UPDATE audit_event SET decision = 'ALLOWED'",
    "DELETE FROM audit_event",
    "TRUNCATE audit_event",
    "DELETE FROM vote",
    "SELECT * FROM gateway.payment",
    "INSERT INTO gateway.refund VALUES ('x','x','x',1,'SUCCESS')",
    "UPDATE staff SET role = 'APPROVER'",
    "ALTER TABLE refund DISABLE TRIGGER ALL"
  })
  void theApiRoleIsRefused(String sql) {
    assertThatThrownBy(() -> {
      if (sql.startsWith("SELECT")) {
        api.sql(sql).query().listOfRows();
      } else {
        api.sql(sql).update();
      }
    }).isInstanceOf(DataAccessException.class).rootCause().hasMessageMatching("(?s).*(permission denied|must be owner).*");
  }

  @Test
  void theApiCannotSendOrSettleARefund() {
    assertThatThrownBy(() -> api.sql("UPDATE refund SET state = 'SENDING' WHERE id = ?").param(ready).update()).hasMessageContaining("may not move a refund");
    assertThatThrownBy(() -> api.sql("UPDATE refund SET state = 'SUCCESS' WHERE id = ?").param(ready).update()).hasMessageContaining("cannot move");
    assertThatThrownBy(() -> api.sql("UPDATE refund SET amount_paise = 1 WHERE id = ?").param(ready).update()).hasMessageContaining("immutable");
  }

  @Test
  void approvalCannotBeSkippedOrForged() {
    assertThatThrownBy(() -> api.sql("UPDATE refund SET state = 'READY' WHERE id = ?").param(waiting).update()).hasMessageContaining("no approved ticket");
    assertThatThrownBy(() -> api.sql("UPDATE ticket SET state = 'APPROVED' WHERE refund_id = ?").param(waiting).update()).hasMessageContaining("0 of 1 votes");
    assertThatThrownBy(() -> api.sql("UPDATE ticket SET required_votes = 2 WHERE refund_id = ?").param(waiting).update()).hasMessageContaining("immutable");
  }

  @Test
  void theWorkerCannotReadPersonalData() {
    for (String sql : new String[] {"SELECT name FROM customer", "SELECT note FROM orders", "SELECT ship_to FROM orders", "SELECT password_hash FROM staff"}) {
      assertThatThrownBy(() -> shop.base.worker.db.sql(sql).query().listOfRows()).rootCause().hasMessageContaining("permission denied");
    }
  }

  @Test
  void evenTheOwnerCannotEditTheAuditLogUnnoticed() throws Exception {
    Shop other = new Shop();
    JdbcClient owner = other.base.owner.db;
    assertThatThrownBy(() -> owner.sql("UPDATE audit_event SET decision = 'x'").update()).hasMessageContaining("append-only");
    Customer aarav = other.base.customer("aarav@example.com");
    other.confirm(aarav, other.quote(aarav, "SN-10484", Reason.DAMAGED, 1));
    owner.sql("ALTER TABLE audit_event DISABLE TRIGGER audit_append_only").update();
    owner.sql("UPDATE audit_event SET decision = 'x' WHERE seq = 2").update();
    assertThat(owner.sql("SELECT audit_first_break()").query(Long.class).single()).isEqualTo(2);
  }
}
