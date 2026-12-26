package dev.shopnest.auth;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
class SecurityConfig {

  @Bean
  @Profile("api")
  SecurityFilterChain api(HttpSecurity http, Sessions sessions) throws Exception {
    return stateless(http)
        .addFilterBefore(new SessionFilter(sessions), UsernamePasswordAuthenticationFilter.class)
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(HttpMethod.GET, "/api/products", "/actuator/health/**").permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/login", "/api/staff/login", "/webhooks/gateway").permitAll()
                    .requestMatchers("/api/staff/me", "/api/staff/logout").hasAnyRole("ADMIN", "APPROVER", "OPS")
                    .requestMatchers("/api/staff/admin/**").hasRole("ADMIN")
                    .requestMatchers("/api/staff/tickets/**").hasRole("APPROVER")
                    .requestMatchers("/api/staff/ops/**").hasRole("OPS")
                    .requestMatchers("/api/staff/**").denyAll()
                    .requestMatchers("/api/**").hasRole("CUSTOMER")
                    .anyRequest().denyAll())
        .build();
  }

  /** The mock provider checks its own API keys on every call. */
  @Bean
  @Profile("gateway & !api")
  SecurityFilterChain gateway(HttpSecurity http) throws Exception {
    return stateless(http).authorizeHttpRequests(auth -> auth.anyRequest().permitAll()).build();
  }

  private static HttpSecurity stateless(HttpSecurity http) throws Exception {
    return http
        // CSRF is enforced by SessionFilter against a per-session token.
        .csrf(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        // Set the status directly. sendError would start a second, anonymous dispatch that turns 403 into 401.
        .exceptionHandling(e -> e
            .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED))
            .accessDeniedHandler((request, response, denied) -> response.setStatus(HttpStatus.FORBIDDEN.value())));
  }

  /** Stops Spring Boot from creating its default user with a generated password. */
  @Bean
  UserDetailsService noDefaultUser() {
    return name -> {
      throw new UsernameNotFoundException("unused");
    };
  }
}
