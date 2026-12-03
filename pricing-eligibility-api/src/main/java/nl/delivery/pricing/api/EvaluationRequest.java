package nl.delivery.pricing.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import nl.delivery.pricing.domain.DeliveryType;
import nl.delivery.pricing.domain.PostalCode;

public record EvaluationRequest(
    @NotNull UUID requestId,
    @NotBlank
        @Size(max = 10)
        @Pattern(
            regexp = PostalCode.PATTERN,
            message = "must be a valid Dutch postal code, for example 1234 AB")
        String originPostalCode,
    @NotBlank
        @Size(max = 10)
        @Pattern(
            regexp = PostalCode.PATTERN,
            message = "must be a valid Dutch postal code, for example 1234 AB")
        String destinationPostalCode,
    @NotNull @Positive Integer weightInGrams,
    @NotNull DeliveryType deliveryType) {}
