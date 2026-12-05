package nl.delivery.pricing.domain;

import java.math.BigDecimal;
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
    BigDecimal maxMatchingSurcharge = null;
    for (TariffProperties.UrbanArea urbanArea : tariff.urbanAreas()) {
      if (inRange(input.origin().area(), urbanArea)
          || inRange(input.destination().area(), urbanArea)) {
        BigDecimal surcharge = urbanArea.surcharge();
        if (maxMatchingSurcharge == null || surcharge.compareTo(maxMatchingSurcharge) > 0) {
          maxMatchingSurcharge = surcharge;
        }
      }
    }
    return maxMatchingSurcharge == null
        ? Optional.empty()
        : Optional.of(new Component("URBAN_AREA_SURCHARGE", new Money(maxMatchingSurcharge)));
  }

  private static boolean inRange(int area, TariffProperties.UrbanArea urban) {
    return area >= urban.from() && area <= urban.to();
  }
}
