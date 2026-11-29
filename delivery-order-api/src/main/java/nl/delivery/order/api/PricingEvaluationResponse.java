package nl.delivery.order.api;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record PricingEvaluationResponse(
        UUID requestId,
        @JsonDeserialize(using = StrictBooleanDeserializer.class) Boolean eligible,
        Price price,
        List<PriceComponent> priceComponents,
        String rejectionCode,
        String message,
        OffsetDateTime evaluatedAt) {

    public record Price(BigDecimal amount, String currency) {}
    public record PriceComponent(String type, BigDecimal amount) {}
}
