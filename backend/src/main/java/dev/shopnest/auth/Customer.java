package dev.shopnest.auth;

/** A signed-in customer. The id comes from the session row and never from a request body. */
public record Customer(long id, String name, String sessionHash, String csrfToken) implements SessionUser {}
