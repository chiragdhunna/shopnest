package dev.shopnest.worker;

import java.util.Optional;

/** The payment provider as the worker sees it. */
public interface RefundGateway {
  /** What the provider reports about one refund. Every field is compared with our own record. */
  record ProviderRefund(String id, String merchantRef, String paymentId, long amountPaise, String currency, String state) {}

  /** The request may or may not have taken effect. This is not a failure. */
  class Uncertain extends Exception {
    public Uncertain(String message) {
      super(message);
    }
  }

  ProviderRefund send(String merchantRef, String paymentId, long amountPaise) throws Uncertain;

  /** Empty when the provider has no record, which does not prove a request is not still in flight. */
  Optional<ProviderRefund> inquire(String merchantRef) throws Uncertain;
}
