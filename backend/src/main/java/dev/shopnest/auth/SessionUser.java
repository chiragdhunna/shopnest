package dev.shopnest.auth;

public sealed interface SessionUser permits Customer, Staff {
  String sessionHash();

  String csrfToken();
}
