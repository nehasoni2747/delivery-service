package nl.delivery.pricing.domain;

import java.util.Optional;

public interface PriceComponentRule {
  Optional<Component> evaluate(PricingInput input);

  record Component(String type, Money amount) {}
}
