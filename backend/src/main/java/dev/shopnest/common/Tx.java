package dev.shopnest.common;

import java.util.function.Supplier;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs work in one READ COMMITTED transaction, restarting it from scratch after a deadlock. */
@Component
public class Tx {
  private final TransactionTemplate template;
  private final JdbcClient db;

  public Tx(TransactionTemplate template, JdbcClient db) {
    this.template = template;
    this.db = db;
  }

  public <T> T run(Supplier<T> work) {
    for (int attempt = 1; ; attempt++) {
      try {
        return template.execute(
            status -> {
              db.sql("SET LOCAL lock_timeout = '5s'").update();
              return work.get();
            });
      } catch (ConcurrencyFailureException e) {
        if (attempt == 3) {
          throw e;
        }
      }
    }
  }
}
