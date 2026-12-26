package dev.shopnest.auth;

import dev.shopnest.common.ApiException;
import dev.shopnest.common.Hashes;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/** Opaque server-side sessions. Only a hash of the token is stored. */
@Component
@Profile("api")
public class Sessions {
  private static final BCryptPasswordEncoder BCRYPT = new BCryptPasswordEncoder();
  // Compared against when the account does not exist, so both paths take the same time.
  private static final String DUMMY_HASH = BCRYPT.encode(Hashes.randomToken());

  private final JdbcClient db;

  public Sessions(JdbcClient db) {
    this.db = db;
  }

  public record Opened(String token, SessionUser user) {}

  private record Account(long id, String name, String role, String passwordHash, String totpSecret) {}

  public Opened loginCustomer(String email, String password) {
    Optional<Account> found =
        db.sql("SELECT id, name, 'CUSTOMER' AS role, password_hash, '' AS totp_secret FROM customer WHERE email = lower(?)")
            .param(email)
            .query(Account.class)
            .optional();
    Account account = checkPassword(found, password);
    String token = Hashes.randomToken();
    String csrf = open(token, "CUSTOMER", account.id(), "2 hours");
    return new Opened(token, new Customer(account.id(), account.name(), Hashes.sha256(token), csrf));
  }

  public Opened loginStaff(String username, String password, String code) {
    Optional<Account> found =
        db.sql("SELECT id, name, role, password_hash, totp_secret FROM staff WHERE username = ? AND active")
            .param(username)
            .query(Account.class)
            .optional();
    Account account = checkPassword(found, password);
    useCode(account.id(), account.totpSecret(), "LOGIN", code);
    String token = Hashes.randomToken();
    String csrf = open(token, "STAFF", account.id(), "8 hours");
    return new Opened(token, new Staff(account.id(), account.name(), account.role(), Hashes.sha256(token), csrf));
  }

  /** A fresh second factor for one sensitive action. Each code is accepted once. */
  public void stepUp(Staff staff, String purpose, String code) {
    String secret =
        db.sql("SELECT totp_secret FROM staff WHERE id = ? AND active").param(staff.id()).query(String.class)
            .optional().orElseThrow(Sessions::denied);
    useCode(staff.id(), secret, purpose, code);
  }

  private void useCode(long staffId, String secret, String purpose, String code) {
    long now = System.currentTimeMillis() / 1000;
    long step = Totp.matchingStep(secret, code, now).orElseThrow(Sessions::denied);
    try {
      db.sql("INSERT INTO totp_use (staff_id, purpose, time_step) VALUES (?, ?, ?)")
          .params(staffId, purpose, step)
          .update();
    } catch (DuplicateKeyException e) {
      throw new ApiException(
          HttpStatus.UNAUTHORIZED, "CODE_USED", "That code was already used. Wait for the next one");
    }
  }

  private static Account checkPassword(Optional<Account> found, String password) {
    boolean ok = BCRYPT.matches(password, found.map(Account::passwordHash).orElse(DUMMY_HASH));
    if (!ok || found.isEmpty()) {
      throw denied();
    }
    return found.get();
  }

  private static ApiException denied() {
    return new ApiException(HttpStatus.UNAUTHORIZED, "SIGN_IN_FAILED", "Those details don't match");
  }

  private String open(String token, String audience, long subject, String lifetime) {
    String csrf = Hashes.randomToken();
    db.sql(
            "INSERT INTO session (token_hash, audience, subject_id, csrf_token, expires_at)"
                + " VALUES (?, ?, ?, ?, now() + ?::interval)")
        .params(Hashes.sha256(token), audience, subject, csrf, lifetime)
        .update();
    return csrf;
  }

  /** Resolves a cookie to a live user, or empty when it is unknown, idle, expired or revoked. */
  Optional<SessionUser> resolve(String token, String audience) {
    String hash = Hashes.sha256(token);
    record Row(long subjectId, String csrfToken) {}
    Optional<Row> row =
        db.sql(
                "UPDATE session SET last_seen = now() WHERE token_hash = ? AND audience = ? AND NOT revoked"
                    + " AND expires_at > now() AND last_seen > now() - interval '30 minutes'"
                    + " RETURNING subject_id, csrf_token")
            .params(hash, audience)
            .query((rs, i) -> new Row(rs.getLong(1), rs.getString(2)))
            .optional();
    if (row.isEmpty()) {
      return Optional.empty();
    }
    long id = row.get().subjectId();
    String csrf = row.get().csrfToken();
    if (audience.equals("CUSTOMER")) {
      return db.sql("SELECT name FROM customer WHERE id = ?").param(id).query(String.class).optional()
          .map(name -> new Customer(id, name, hash, csrf));
    }
    return db.sql("SELECT name, role FROM staff WHERE id = ? AND active")
        .param(id)
        .query((rs, i) -> (SessionUser) new Staff(id, rs.getString(1), rs.getString(2), hash, csrf))
        .optional();
  }

  public void close(SessionUser user) {
    db.sql("UPDATE session SET revoked = TRUE WHERE token_hash = ?").param(user.sessionHash()).update();
  }
}
