package nl.delivery.pricing.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import nl.delivery.pricing.domain.DeliveryType;
import nl.delivery.pricing.domain.Money;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "tariff")
public record TariffProperties(
    @Positive int maxWeightGrams,
    @NotEmpty Map<DeliveryType, BigDecimal> basePrices,
    @NotEmpty List<@Valid WeightBand> weightBands,
    @NotEmpty List<@Valid UrbanArea> urbanAreas) {

  public record WeightBand(@Positive int upToGrams, @NotNull BigDecimal surcharge) {}

  public record UrbanArea(@Positive int from, @Positive int to, @NotNull BigDecimal surcharge) {}

  @AssertTrue(
      message =
          "tariffs must have valid amounts, ordered weight bands covering the limit, and valid urban ranges")
  public boolean isValidTariff() {
    if (maxWeightGrams <= 0
        || basePrices == null
        || weightBands == null
        || weightBands.isEmpty()
        || urbanAreas == null
        || urbanAreas.isEmpty()) return false;
    try {
      BigDecimal maxBase = BigDecimal.ZERO;
      for (DeliveryType type : DeliveryType.values()) {
        var price = new Money(basePrices.get(type)).amount();
        maxBase = maxBase.max(price);
      }
      int previous = 0;
      BigDecimal maxSurcharge = BigDecimal.ZERO;
      for (WeightBand band : weightBands) {
        if (band == null || band.upToGrams() <= previous) return false;
        previous = band.upToGrams();
        maxSurcharge = maxSurcharge.max(new Money(band.surcharge()).amount());
      }
      BigDecimal maxUrban = BigDecimal.ZERO;
      for (UrbanArea urbanArea : urbanAreas) {
        if (urbanArea == null
            || urbanArea.from() < 1000
            || urbanArea.to() > 9999
            || urbanArea.from() > urbanArea.to()) return false;
        maxUrban = maxUrban.max(new Money(urbanArea.surcharge()).amount());
      }
      return previous >= maxWeightGrams
          && maxBase.add(maxSurcharge).add(maxUrban).compareTo(new BigDecimal("99999999.99")) <= 0;
    } catch (NullPointerException | IllegalArgumentException | ArithmeticException exception) {
      return false;
    }
  }
}
