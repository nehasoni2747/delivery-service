package nl.delivery.pricing.domain;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import nl.delivery.pricing.api.EvaluationRequest;
import nl.delivery.pricing.api.EvaluationResponse;
import org.springframework.stereotype.Service;

@Service
public class PricingEvaluationService {
  private final List<EligibilityRule> eligibilityRules;
  private final List<PriceComponentRule> priceRules;

  public PricingEvaluationService(
      List<EligibilityRule> eligibilityRules, List<PriceComponentRule> priceRules) {
    this.eligibilityRules = List.copyOf(eligibilityRules);
    this.priceRules = List.copyOf(priceRules);
  }

  public EvaluationResponse evaluate(EvaluationRequest request) {
    var at = OffsetDateTime.now(ZoneOffset.UTC);
    var input =
        new PricingInput(
            new PostalCode(request.originPostalCode()),
            new PostalCode(request.destinationPostalCode()),
            request.weightInGrams(),
            request.deliveryType());
    for (var rule : eligibilityRules) {
      var rejection = rule.evaluate(input);
      if (rejection.isPresent()) {
        return new EvaluationResponse(
            request.requestId(),
            false,
            null,
            List.of(),
            rejection.get().code(),
            rejection.get().message(),
            at);
      }
    }
    var components = priceRules.stream().flatMap(rule -> rule.evaluate(input).stream()).toList();
    var total =
        components.stream()
            .map(PriceComponentRule.Component::amount)
            .reduce(new Money(BigDecimal.ZERO), Money::plus);
    var responseComponents =
        components.stream()
            .map(c -> new EvaluationResponse.PriceComponent(c.type(), c.amount().amount()))
            .toList();
    return new EvaluationResponse(
        request.requestId(),
        true,
        new EvaluationResponse.Price(total.amount(), "EUR"),
        responseComponents,
        null,
        null,
        at);
  }
}
