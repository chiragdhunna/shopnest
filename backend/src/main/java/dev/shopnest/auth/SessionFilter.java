package dev.shopnest.auth;

import dev.shopnest.common.Hashes;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Turns a session cookie into an authenticated user. Staff and customers use different cookies, and
 * each cookie is only read on its own half of the API, so a customer session is never a staff one.
 */
class SessionFilter extends OncePerRequestFilter {
  static final String CUSTOMER_COOKIE = "shopnest_session";
  static final String STAFF_COOKIE = "shopnest_staff";
  private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS");

  private final Sessions sessions;

  SessionFilter(Sessions sessions) {
    this.sessions = sessions;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    boolean staffSide = request.getRequestURI().startsWith("/api/staff/");
    Optional<SessionUser> user =
        cookie(request, staffSide ? STAFF_COOKIE : CUSTOMER_COOKIE)
            .flatMap(token -> sessions.resolve(token, staffSide ? "STAFF" : "CUSTOMER"));
    // A signed-in write must also carry the token that only our own page can read.
    boolean trusted =
        user.isPresent()
            && (SAFE.contains(request.getMethod())
                || Hashes.same(user.get().csrfToken(), request.getHeader("X-CSRF-Token")));
    if (trusted) {
      String role = user.get() instanceof Staff staff ? staff.role() : "CUSTOMER";
      SecurityContext context = SecurityContextHolder.createEmptyContext();
      context.setAuthentication(
          UsernamePasswordAuthenticationToken.authenticated(
              user.get(), null, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
      SecurityContextHolder.setContext(context);
    }
    chain.doFilter(request, response);
  }

  private static Optional<String> cookie(HttpServletRequest request, String name) {
    if (request.getCookies() == null) {
      return Optional.empty();
    }
    for (Cookie cookie : request.getCookies()) {
      if (cookie.getName().equals(name)) {
        return Optional.of(cookie.getValue());
      }
    }
    return Optional.empty();
  }
}
