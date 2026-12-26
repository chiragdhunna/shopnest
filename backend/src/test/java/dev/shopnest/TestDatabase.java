package dev.shopnest;

import com.zaxxer.hikari.HikariDataSource;
import dev.shopnest.auth.Customer;
import dev.shopnest.common.Audit;
import dev.shopnest.common.Hashes;
import dev.shopnest.common.Tx;
import dev.shopnest.migrate.DemoData;
import dev.shopnest.refund.PolicyRegistry;
import dev.shopnest.refund.RefundLedger;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** One real PostgreSQL per run. Each caller gets its own copy of one migrated, seeded template. */
public final class TestDatabase implements AutoCloseable {
  public static final String SIGNING_KEY = "test-signing-key";
  public static final String PASSWORD = "test-demo-password";
  public static final String TOTP_SEED = "test-totp-seed";
  private static EmbeddedPostgres server;
  private static int count;

  public final String url;
  public final Role owner;
  public final Role api;
  public final Role worker;

  /** The same wiring each process gets, connected as that process's own database role. */
  public static final class Role {
    public final JdbcClient db;
    public final TransactionTemplate template;
    public final Tx tx;
    public final Audit audit;
    public final PolicyRegistry policies;
    public final RefundLedger ledger;
    private final DataSource source;

    Role(DataSource source) {
      this.source = source;
      db = JdbcClient.create(source);
      template = new TransactionTemplate(new DataSourceTransactionManager(source));
      tx = new Tx(template, db);
      audit = new Audit(db);
      policies = new PolicyRegistry(db, SIGNING_KEY);
      ledger = new RefundLedger(db, policies);
    }
  }

  private TestDatabase(String name) {
    url = server.getJdbcUrl("postgres", name);
    owner = new Role(pool("postgres", name));
    api = new Role(pool("shopnest_api", name));
    worker = new Role(pool("shopnest_worker", name));
  }

  private static HikariDataSource pool(String user, String name) {
    HikariDataSource pool = new HikariDataSource();
    pool.setDataSource(server.getDatabase(user, name));
    pool.setMinimumIdle(0);
    pool.setMaximumPoolSize(14);
    return pool;
  }

  @Override
  public void close() {
    for (Role role : new Role[] {owner, api, worker}) {
      ((HikariDataSource) role.source).close();
    }
  }

  private static void buildTemplate() throws Exception {
    server = EmbeddedPostgres.builder().setServerConfig("max_connections", "200").start();
    JdbcClient.create(server.getPostgresDatabase()).sql("CREATE DATABASE template_shop").update();
    DataSource source = server.getDatabase("postgres", "template_shop");
    Flyway.configure().dataSource(source)
        .placeholders(Map.of("api_password", "api", "worker_password", "worker", "gateway_password", "gateway")).load().migrate();
    Role owner = new Role(source);
    new DemoData(owner.db, owner.template, owner.policies, owner.audit, PASSWORD, TOTP_SEED).run();
  }

  public static synchronized TestDatabase create() throws Exception {
    if (server == null) {
      buildTemplate();
    }
    String name = "shop" + ++count;
    JdbcClient.create(server.getPostgresDatabase()).sql("CREATE DATABASE " + name + " TEMPLATE template_shop").update();
    return new TestDatabase(name);
  }

  public Customer customer(String email) {
    long id = owner.db.sql("SELECT id FROM customer WHERE email = ?").param(email).query(Long.class).single();
    return new Customer(id, email, Hashes.sha256("session-" + email), "csrf");
  }

  public long unit(String orderId, int index) {
    return owner.db.sql("SELECT id FROM order_unit WHERE order_id = ? ORDER BY id OFFSET ? LIMIT 1").params(orderId, index)
        .query(Long.class).single();
  }
}
