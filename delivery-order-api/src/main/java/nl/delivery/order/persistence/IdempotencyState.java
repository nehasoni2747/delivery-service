package nl.delivery.order.persistence;

public enum IdempotencyState {
  IN_PROGRESS,
  COMPLETED,
  REJECTED,
  RETRYABLE_FAILURE
}
