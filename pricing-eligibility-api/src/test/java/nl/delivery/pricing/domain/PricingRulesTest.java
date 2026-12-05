package nl.delivery.pricing.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import nl.delivery.pricing.config.TariffProperties;
import org.junit.jupiter.api.Test;

class PricingRulesTest {
  private final TariffProperties tariff =
      new TariffProperties(
          25000,
          Map.of(
              DeliveryType.STANDARD,
              new BigDecimal("7.00"),
              DeliveryType.NEXT_DAY,
              new BigDecimal("9.00"),
              DeliveryType.SAME_DAY,
              new BigDecimal("12.00")),
          List.of(
              new TariffProperties.WeightBand(2000, BigDecimal.ZERO),
              new TariffProperties.WeightBand(25000, new BigDecimal("2.00"))),
          List.of(
              new TariffProperties.UrbanArea(1000, 1099, new BigDecimal("1.50")),
              new TariffProperties.UrbanArea(2000, 2099, new BigDecimal("2.25"))));

  @Test
  void eligibilityRulesUseConfiguredLimitAndSameDayAreas() {
    assertThat(
            new WeightLimitRule(tariff)
                .evaluate(input("1012AB", "5611EM", 25000, DeliveryType.STANDARD)))
        .isEmpty();
    assertThat(
            new WeightLimitRule(tariff)
                .evaluate(input("1012AB", "5611EM", 25001, DeliveryType.STANDARD)))
        .get()
        .extracting(EligibilityRule.Rejection::code)
        .isEqualTo("WEIGHT_LIMIT_EXCEEDED");
    assertThat(
            new SameDayRouteRule().evaluate(input("1012AB", "1012CD", 500, DeliveryType.SAME_DAY)))
        .isEmpty();
    assertThat(
            new SameDayRouteRule().evaluate(input("1012AB", "5611EM", 500, DeliveryType.SAME_DAY)))
        .get()
        .extracting(EligibilityRule.Rejection::code)
        .isEqualTo("SAME_DAY_ROUTE_UNAVAILABLE");
  }

  @Test
  void priceRulesUseConfiguredAmountsAndRoute() {
    var input = input("1012AB", "5611EM", 2001, DeliveryType.STANDARD);
    assertThat(new BasePriceRule(tariff).evaluate(input).orElseThrow().amount().amount())
        .isEqualByComparingTo("7.00");
    assertThat(new WeightSurchargeRule(tariff).evaluate(input).orElseThrow().amount().amount())
        .isEqualByComparingTo("2.00");
    assertThat(new UrbanAreaSurchargeRule(tariff).evaluate(input).orElseThrow().amount().amount())
        .isEqualByComparingTo("1.50");
    assertThat(
            new UrbanAreaSurchargeRule(tariff)
                .evaluate(input("5611EM", "5612AB", 500, DeliveryType.STANDARD)))
        .isEmpty();
    assertThat(
            new UrbanAreaSurchargeRule(tariff)
                .evaluate(input("2001AB", "5612AB", 500, DeliveryType.STANDARD))
                .orElseThrow()
                .amount()
                .amount())
        .isEqualByComparingTo("2.25");
  }

  private static PricingInput input(
      String origin, String destination, int weight, DeliveryType type) {
    return new PricingInput(new PostalCode(origin), new PostalCode(destination), weight, type);
  }
}
