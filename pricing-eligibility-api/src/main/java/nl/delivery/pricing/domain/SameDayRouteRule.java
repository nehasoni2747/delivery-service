package nl.delivery.pricing.domain;

import java.util.Optional;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(2)
public class SameDayRouteRule implements EligibilityRule {
  public Optional<Rejection> evaluate(PricingInput input) {
    return input.deliveryType() == DeliveryType.SAME_DAY
            && input.origin().area() != input.destination().area()
        ? Optional.of(
            new Rejection(
                "SAME_DAY_ROUTE_UNAVAILABLE",
                "Same-day delivery requires origin and destination in the same postal-code area."))
        : Optional.empty();
  }
}
