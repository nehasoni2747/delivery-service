package nl.delivery.pricing.domain;

import java.util.Optional;
import nl.delivery.pricing.config.TariffProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(1)
public class BasePriceRule implements PriceComponentRule {
  private final TariffProperties tariff;

  public BasePriceRule(TariffProperties tariff) {
    this.tariff = tariff;
  }

  public Optional<Component> evaluate(PricingInput input) {
    return Optional.of(
        new Component("BASE_PRICE", new Money(tariff.basePrices().get(input.deliveryType()))));
  }
}
