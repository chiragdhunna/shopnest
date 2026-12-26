package dev.shopnest.refund;

public enum RefundState {
  AWAIT_REVIEW,
  READY,
  SENDING,
  PENDING_PROVIDER,
  UNKNOWN,
  SUCCESS,
  FAILED_FINAL,
  CANCELLED;

  /** Nothing has been sent, so the hold may be released without asking the provider. */
  public boolean unsent() {
    return this == AWAIT_REVIEW || this == READY;
  }

  public boolean live() {
    return this != SUCCESS && this != FAILED_FINAL && this != CANCELLED;
  }
}
