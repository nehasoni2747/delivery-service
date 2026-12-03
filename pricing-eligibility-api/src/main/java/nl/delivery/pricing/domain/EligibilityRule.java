package nl.delivery.pricing.domain;

import java.util.Optional;

public interface EligibilityRule {
  Optional<Rejection> evaluate(PricingInput input);

  record Rejection(String code, String message) {}
}
