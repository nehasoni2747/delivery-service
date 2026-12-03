package nl.delivery.pricing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

public record Money(BigDecimal amount) {
  public Money {
    amount = Objects.requireNonNull(amount, "amount").setScale(2, RoundingMode.UNNECESSARY);
    if (amount.signum() < 0) throw new IllegalArgumentException("Amount must be non-negative");
  }

  public Money plus(Money other) {
    return new Money(amount.add(other.amount));
  }
}
