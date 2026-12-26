package dev.shopnest.auth;

public record Staff(long id, String name, String role, String sessionHash, String csrfToken) implements SessionUser {
  public String actor() {
    return "staff:" + id;
  }
}
