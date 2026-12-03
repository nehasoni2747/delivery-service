package nl.delivery.pricing.domain;

import java.util.Optional;
import nl.delivery.pricing.config.TariffProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(1)
public class WeightLimitRule implements EligibilityRule {
  private final TariffProperties tariff;

  public WeightLimitRule(TariffProperties tariff) {
    this.tariff = tariff;
  }

  public Optional<Rejection> evaluate(PricingInput input) {
    return input.weightInGrams() > tariff.maxWeightGrams()
        ? Optional.of(
            new Rejection(
                "WEIGHT_LIMIT_EXCEEDED",
                "The maximum supported parcel weight is " + tariff.maxWeightGrams() + " grams."))
        : Optional.empty();
  }
}
