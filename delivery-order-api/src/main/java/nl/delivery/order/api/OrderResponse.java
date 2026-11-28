package nl.delivery.order.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record OrderResponse(
        UUID orderId,
        String customerReference,
        String status,
        Price price,
        String rejectionCode,
        String message,
        OffsetDateTime createdAt) {

    public record Price(BigDecimal amount, String currency) {}
}
