package nl.delivery.pricing.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class TariffPropertiesTest {
  private final ApplicationContextRunner context =
      new ApplicationContextRunner()
          .withUserConfiguration(Config.class)
          .withPropertyValues(
              "tariff.max-weight-grams=25000",
              "tariff.base-prices.STANDARD=4.95",
              "tariff.base-prices.NEXT_DAY=6.95",
              "tariff.base-prices.SAME_DAY=11.95",
              "tariff.weight-bands[0].up-to-grams=25000",
              "tariff.weight-bands[0].surcharge=1.00",
              "tariff.urban-areas[0].from=1000",
              "tariff.urban-areas[0].to=1099",
              "tariff.urban-areas[0].surcharge=1.00");

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(TariffProperties.class)
  static class Config {}

  @Test
  void acceptsValidConfiguration() {
    context.run(
        result -> {
          assertThat(result).hasNotFailed();
          assertThat(result.getBean(TariffProperties.class).maxWeightGrams()).isEqualTo(25000);
        });
  }

  @Test
  void rejectsInvalidLimitsAmountsBandsAndAreasAtStartup() {
    for (String property :
        new String[] {
          "tariff.max-weight-grams=0", "tariff.base-prices.STANDARD=-1",
          "tariff.base-prices.STANDARD=0.001", "tariff.weight-bands[0].up-to-grams=20000",
          "tariff.urban-areas[0].from=1100", "tariff.urban-areas[0].surcharge=99999999.99"
        }) {
      context.withPropertyValues(property).run(result -> assertThat(result).hasFailed());
    }
  }
}
