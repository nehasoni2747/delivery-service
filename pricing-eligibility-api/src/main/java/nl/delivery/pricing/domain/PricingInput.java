package nl.delivery.pricing.domain;

public record PricingInput(
    PostalCode origin, PostalCode destination, int weightInGrams, DeliveryType deliveryType) {}
