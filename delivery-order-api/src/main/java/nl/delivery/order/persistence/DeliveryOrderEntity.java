package nl.delivery.order.persistence;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import nl.delivery.order.domain.DeliveryOrder;
import nl.delivery.order.domain.DeliveryType;

@Entity
@Table(name = "delivery_orders")
public class DeliveryOrderEntity {
  @Id private UUID id;

  @Column(name = "customer_reference", nullable = false, length = 100)
  private String customerReference;

  @Column(name = "sender_name", nullable = false, length = 120)
  private String senderName;

  @Column(name = "sender_postal_code", nullable = false, length = 10)
  private String senderPostalCode;

  @Column(name = "sender_country_code", nullable = false, length = 2)
  private String senderCountryCode;

  @Column(name = "recipient_name", nullable = false, length = 120)
  private String recipientName;

  @Column(name = "recipient_postal_code", nullable = false, length = 10)
  private String recipientPostalCode;

  @Column(name = "recipient_country_code", nullable = false, length = 2)
  private String recipientCountryCode;

  @Column(name = "weight_in_grams", nullable = false)
  private int weightInGrams;

  @Column(name = "delivery_type", nullable = false, length = 20)
  private String deliveryType;

  @Column(name = "price_amount", nullable = false, precision = 10, scale = 2)
  private BigDecimal priceAmount;

  @Column(name = "price_currency", nullable = false, length = 3)
  private String priceCurrency;

  @ElementCollection(fetch = FetchType.EAGER)
  @CollectionTable(
      name = "delivery_order_price_components",
      joinColumns = @JoinColumn(name = "order_id"))
  @OrderColumn(name = "component_order")
  private List<PriceComponentValue> priceComponents = new ArrayList<>();

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  protected DeliveryOrderEntity() {}

  public DeliveryOrderEntity(DeliveryOrder order) {
    this.id = order.id();
    this.customerReference = order.customerReference();
    this.senderName = order.sender().name();
    this.senderPostalCode = order.sender().postalCode();
    this.senderCountryCode = order.sender().countryCode();
    this.recipientName = order.recipient().name();
    this.recipientPostalCode = order.recipient().postalCode();
    this.recipientCountryCode = order.recipient().countryCode();
    this.weightInGrams = order.weightInGrams();
    this.deliveryType = order.deliveryType().name();
    this.priceAmount = order.priceAmount();
    this.priceCurrency = order.priceCurrency();
    this.priceComponents =
        new ArrayList<>(order.priceComponents().stream().map(PriceComponentValue::new).toList());
    this.createdAt = order.createdAt();
  }

  public DeliveryOrder toDomain() {
    return new DeliveryOrder(
        id,
        customerReference,
        new DeliveryOrder.Party(senderName, senderPostalCode, senderCountryCode),
        new DeliveryOrder.Party(recipientName, recipientPostalCode, recipientCountryCode),
        weightInGrams,
        DeliveryType.valueOf(deliveryType),
        priceAmount,
        priceCurrency,
        priceComponents.stream().map(PriceComponentValue::toDomain).toList(),
        createdAt);
  }

  @Embeddable
  public static class PriceComponentValue {
    @Column(name = "component_type", nullable = false, length = 64)
    private String type;

    @Column(name = "amount", nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    protected PriceComponentValue() {}

    private PriceComponentValue(DeliveryOrder.PriceComponent component) {
      this.type = component.type();
      this.amount = component.amount();
    }

    private DeliveryOrder.PriceComponent toDomain() {
      return new DeliveryOrder.PriceComponent(type, amount);
    }
  }
}
