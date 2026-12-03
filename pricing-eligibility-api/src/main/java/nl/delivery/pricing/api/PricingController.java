package nl.delivery.pricing.api;

import nl.delivery.pricing.domain.DeliveryType;
import nl.delivery.pricing.domain.PricingEvaluationService;
import nl.delivery.pricing.generated.api.ApiApi;
import nl.delivery.pricing.generated.model.Price;
import nl.delivery.pricing.generated.model.PriceComponent;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PricingController implements ApiApi {
  private final PricingEvaluationService pricingPolicy;

  public PricingController(PricingEvaluationService pricingPolicy) {
    this.pricingPolicy = pricingPolicy;
  }

  @Override
  public ResponseEntity<nl.delivery.pricing.generated.model.EvaluationResponse> evaluatePrice(
      nl.delivery.pricing.generated.model.EvaluationRequest request) {
    var evaluation =
        pricingPolicy.evaluate(
            new EvaluationRequest(
                request.getRequestId(),
                request.getOriginPostalCode(),
                request.getDestinationPostalCode(),
                request.getWeightInGrams(),
                DeliveryType.valueOf(request.getDeliveryType().getValue())));
    var response =
        new nl.delivery.pricing.generated.model.EvaluationResponse(
            evaluation.requestId(), evaluation.eligible(), evaluation.evaluatedAt());
    if (evaluation.price() != null) {
      response.price(
          new Price().amount(evaluation.price().amount()).currency(evaluation.price().currency()));
    }
    response.priceComponents(
        evaluation.priceComponents().stream()
            .map(
                component ->
                    new PriceComponent()
                        .type(PriceComponent.TypeEnum.fromValue(component.type()))
                        .amount(component.amount()))
            .toList());
    response.rejectionCode(evaluation.rejectionCode());
    response.message(evaluation.message());
    return ResponseEntity.ok(response);
  }
}
