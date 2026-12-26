package dev.shopnest.common;

import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Appends to the hash-chained audit log. Call it last in a transaction: the chain is serialised by
 * a lock that is held until commit. Never pass raw chat text, notes, names or contact details.
 */
@Component
public class Audit {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final JdbcClient db;

  public Audit(JdbcClient db) {
    this.db = db;
  }

  public void append(String actor, String action, String decision, String subject, Map<String, ?> detail) {
    // The trigger fills seq, at and both hashes.
    db.sql(
            "INSERT INTO audit_event (seq, at, actor, action, decision, subject, detail, prev_hash, hash)"
                + " VALUES (0, now(), ?, ?, ?, ?, ?, '', '')")
        .params(actor, action, decision, subject, JSON.writeValueAsString(new TreeMap<>(detail)))
        .update();
  }
}
