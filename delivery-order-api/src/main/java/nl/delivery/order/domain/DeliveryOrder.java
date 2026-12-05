package nl.delivery.order.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record DeliveryOrder(
    UUID id,
    String customerReference,
    Party sender,
    Party recipient,
    int weightInGrams,
    DeliveryType deliveryType,
    BigDecimal priceAmount,
    String priceCurrency,
    List<PriceComponent> priceComponents,
    Instant createdAt) {

  public DeliveryOrder {
    priceComponents = List.copyOf(priceComponents);
  }

  public record Party(String name, String postalCode, String countryCode) {}

  public record PriceComponent(String type, BigDecimal amount) {}
}
