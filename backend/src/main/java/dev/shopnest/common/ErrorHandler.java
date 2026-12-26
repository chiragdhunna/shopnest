package dev.shopnest.common;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class ErrorHandler {
  private static final Logger log = LoggerFactory.getLogger(ErrorHandler.class);

  @ExceptionHandler
  ResponseEntity<Map<String, String>> known(ApiException e) {
    return body(e.status(), e.code(), e.getMessage());
  }

  @ExceptionHandler
  ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
    return body(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "That request was not understood");
  }

  @ExceptionHandler
  ResponseEntity<Map<String, String>> unexpected(Exception e) {
    if (e instanceof ErrorResponse known) {
      return body(HttpStatus.valueOf(known.getStatusCode().value()), "INVALID_REQUEST", "That request was not understood");
    }
    // Type and location only: messages can carry customer data.
    StackTraceElement at = e.getStackTrace().length > 0 ? e.getStackTrace()[0] : null;
    log.error("Unhandled {} at {}", e.getClass().getName(), at);
    log.debug("Details", e);
    return body(HttpStatus.INTERNAL_SERVER_ERROR, "ERROR", "Something went wrong on our side");
  }

  private static ResponseEntity<Map<String, String>> body(HttpStatus status, String code, String message) {
    return ResponseEntity.status(status).body(Map.of("code", code, "message", message));
  }
}
