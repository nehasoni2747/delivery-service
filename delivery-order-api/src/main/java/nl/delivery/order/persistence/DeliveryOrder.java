package nl.delivery.order.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import nl.delivery.order.api.CreateOrderRequest;
import nl.delivery.order.api.PricingEvaluationResponse;

@Entity
@Table(name = "delivery_orders")
public class DeliveryOrder {
    @Id
    private UUID id;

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

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected DeliveryOrder() {}

    public DeliveryOrder(CreateOrderRequest request, PricingEvaluationResponse.Price price, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.customerReference = request.customerReference();
        this.senderName = request.sender().name();
        this.senderPostalCode = normalize(request.sender().postalCode());
        this.senderCountryCode = request.sender().countryCode();
        this.recipientName = request.recipient().name();
        this.recipientPostalCode = normalize(request.recipient().postalCode());
        this.recipientCountryCode = request.recipient().countryCode();
        this.weightInGrams = request.parcel().weightInGrams();
        this.deliveryType = request.deliveryType().name();
        this.priceAmount = price.amount();
        this.priceCurrency = price.currency();
        this.createdAt = createdAt;
    }

    private static String normalize(String postalCode) {
        return postalCode.replaceAll("\\s", "").toUpperCase(java.util.Locale.ROOT);
    }

    public UUID getId() { return id; }
    public String getCustomerReference() { return customerReference; }
    public BigDecimal getPriceAmount() { return priceAmount; }
    public String getPriceCurrency() { return priceCurrency; }
    public Instant getCreatedAt() { return createdAt; }
}
