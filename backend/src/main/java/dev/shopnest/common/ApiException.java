package dev.shopnest.common;

import org.springframework.http.HttpStatus;

/** An error that is safe to show. {@code code} is stable, {@code message} is for people. */
public class ApiException extends RuntimeException {
  private final HttpStatus status;
  private final String code;

  public ApiException(HttpStatus status, String code, String message) {
    super(message);
    this.status = status;
    this.code = code;
  }

  public static ApiException badRequest(String code, String message) {
    return new ApiException(HttpStatus.BAD_REQUEST, code, message);
  }

  public static ApiException conflict(String code, String message) {
    return new ApiException(HttpStatus.CONFLICT, code, message);
  }

  /** Used for both "does not exist" and "is not yours", so the two cannot be told apart. */
  public static ApiException notFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "We can't find that here");
  }

  public HttpStatus status() {
    return status;
  }

  public String code() {
    return code;
  }
}
