package nl.delivery.pricing.domain;

import java.util.Optional;
import nl.delivery.pricing.config.TariffProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(3)
public class UrbanAreaSurchargeRule implements PriceComponentRule {
  private final TariffProperties tariff;

  public UrbanAreaSurchargeRule(TariffProperties tariff) {
    this.tariff = tariff;
  }

  public Optional<Component> evaluate(PricingInput input) {
    var urban = tariff.urbanArea();
    boolean applies =
        inRange(input.origin().area(), urban) || inRange(input.destination().area(), urban);
    return applies
        ? Optional.of(new Component("URBAN_AREA_SURCHARGE", new Money(urban.surcharge())))
        : Optional.empty();
  }

  private static boolean inRange(int area, TariffProperties.UrbanArea urban) {
    return area >= urban.from() && area <= urban.to();
  }
}
