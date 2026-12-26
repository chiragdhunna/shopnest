package dev.shopnest.auth;

import dev.shopnest.common.ApiException;
import dev.shopnest.common.Audit;
import dev.shopnest.common.RateLimiter;
import java.time.Duration;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("api")
class AuthController {
  private final Sessions sessions;
  private final Audit audit;
  private final RateLimiter attempts = new RateLimiter(10, Duration.ofMinutes(5));

  AuthController(Sessions sessions, Audit audit) {
    this.sessions = sessions;
    this.audit = audit;
  }

  record CustomerLogin(String email, String password) {}

  record StaffLogin(String username, String password, String code) {}

  record Me(String name, String role, String csrfToken) {}

  @PostMapping("/api/login")
  ResponseEntity<Me> login(@RequestBody CustomerLogin body) {
    require(body.email(), body.password());
    attempts.check("c:" + body.email().toLowerCase());
    Sessions.Opened opened = sessions.loginCustomer(body.email(), body.password());
    return withCookie(opened, SessionFilter.CUSTOMER_COOKIE, "/api");
  }

  @PostMapping("/api/staff/login")
  ResponseEntity<Me> staffLogin(@RequestBody StaffLogin body) {
    require(body.username(), body.password(), body.code());
    attempts.check("s:" + body.username());
    Sessions.Opened opened = sessions.loginStaff(body.username(), body.password(), body.code());
    audit.append(((Staff) opened.user()).actor(), "staff_login", "ALLOWED", null, Map.of());
    return withCookie(opened, SessionFilter.STAFF_COOKIE, "/api/staff");
  }

  @GetMapping("/api/me")
  Me me(@AuthenticationPrincipal Customer customer) {
    return describe(customer);
  }

  @GetMapping("/api/staff/me")
  Me staffMe(@AuthenticationPrincipal Staff staff) {
    return describe(staff);
  }

  @PostMapping("/api/logout")
  void logout(@AuthenticationPrincipal Customer customer) {
    sessions.close(customer);
  }

  @PostMapping("/api/staff/logout")
  void staffLogout(@AuthenticationPrincipal Staff staff) {
    sessions.close(staff);
  }

  private static ResponseEntity<Me> withCookie(Sessions.Opened opened, String name, String path) {
    ResponseCookie cookie =
        ResponseCookie.from(name, opened.token()).httpOnly(true).sameSite("Strict").secure(true).path(path).build();
    return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie.toString()).body(describe(opened.user()));
  }

  private static Me describe(SessionUser user) {
    if (user instanceof Staff staff) {
      return new Me(staff.name(), staff.role(), staff.csrfToken());
    }
    Customer customer = (Customer) user;
    return new Me(customer.name(), "CUSTOMER", customer.csrfToken());
  }

  private static void require(String... values) {
    for (String value : values) {
      if (value == null || value.isBlank() || value.length() > 200) {
        throw ApiException.badRequest("MISSING_FIELD", "Fill in every field");
      }
    }
  }
}
