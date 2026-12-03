package nl.delivery.pricing.domain;

import java.util.Optional;
import nl.delivery.pricing.config.TariffProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(2)
public class WeightSurchargeRule implements PriceComponentRule {
  private final TariffProperties tariff;

  public WeightSurchargeRule(TariffProperties tariff) {
    this.tariff = tariff;
  }

  public Optional<Component> evaluate(PricingInput input) {
    var band =
        tariff.weightBands().stream()
            .filter(b -> input.weightInGrams() <= b.upToGrams())
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("No weight band covers eligible parcel"));
    return Optional.of(new Component("WEIGHT_SURCHARGE", new Money(band.surcharge())));
  }
}
