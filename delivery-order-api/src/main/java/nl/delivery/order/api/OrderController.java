package nl.delivery.order.api;

import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import java.util.UUID;
import nl.delivery.order.domain.DeliveryType;
import nl.delivery.order.generated.api.ApiApi;
import nl.delivery.order.service.OrderApplicationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OrderController implements ApiApi {
  private final OrderApplicationService orderService;
  private final Validator validator;

  public OrderController(OrderApplicationService orderService, Validator validator) {
    this.orderService = orderService;
    this.validator = validator;
  }

  @Override
  public ResponseEntity<?> createDeliveryOrder(
      String idempotencyKey,
      nl.delivery.order.generated.model.CreateOrderRequest input,
      String correlationId) {
    var request =
        new CreateOrderRequest(
            input.getCustomerReference(),
            party(input.getSender()),
            party(input.getRecipient()),
            new CreateOrderRequest.Parcel(input.getParcel().getWeightInGrams()),
            DeliveryType.valueOf(input.getDeliveryType().getValue()));
    var violations = validator.validate(request);
    if (!violations.isEmpty()) throw new ConstraintViolationException(violations);
    var result = orderService.create(idempotencyKey, request);
    return switch (result.outcome()) {
      case CREATED ->
          ResponseEntity.created(OrderApplicationService.location(result.response().orderId()))
              .body(contractResponse(result.response()));
      case REPLAY -> ResponseEntity.ok(contractResponse(result.response()));
      case IN_PROGRESS ->
          ResponseEntity.status(HttpStatus.ACCEPTED)
              .header("Retry-After", "2")
              .body(
                  java.util.Map.of(
                      "status",
                      "IN_PROGRESS",
                      "message",
                      "The request is still being processed. Retry with the same idempotency key."));
      case REJECTED ->
          problem(
              HttpStatus.UNPROCESSABLE_ENTITY,
              "Delivery not eligible",
              result.code(),
              result.message());
      case UNAVAILABLE ->
          problem(
              HttpStatus.SERVICE_UNAVAILABLE,
              "Pricing unavailable",
              result.code(),
              result.message());
      case INTEGRATION_FAILURE ->
          problem(
              HttpStatus.BAD_GATEWAY, "Pricing integration error", result.code(), result.message());
    };
  }

  private static ResponseEntity<ProblemDetail> problem(
      HttpStatus status, String title, String code, String detail) {
    var problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setTitle(title);
    problem.setProperty("code", code);
    var response = ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON);
    if (status == HttpStatus.SERVICE_UNAVAILABLE) response.header("Retry-After", "2");
    return response.body(problem);
  }

  @Override
  public ResponseEntity<?> getDeliveryOrder(UUID orderId) {
    return ResponseEntity.ok(contractResponse(orderService.get(orderId)));
  }

  private static CreateOrderRequest.Party party(nl.delivery.order.generated.model.Party party) {
    return new CreateOrderRequest.Party(
        party.getName(), party.getPostalCode(), party.getCountryCode().getValue());
  }

  private static nl.delivery.order.generated.model.OrderResponse contractResponse(
      OrderResponse order) {
    var price =
        new nl.delivery.order.generated.model.Price(
            order.price().amount(), order.price().currency());
    return new nl.delivery.order.generated.model.OrderResponse(
            order.orderId(),
            order.customerReference(),
            nl.delivery.order.generated.model.OrderResponse.StatusEnum.CONFIRMED,
            price,
            order.createdAt())
        .priceComponents(
            order.priceComponents().stream()
                .map(
                    component ->
                        new nl.delivery.order.generated.model.PriceComponent()
                            .type(component.type())
                            .amount(component.amount()))
                .toList());
  }
}
