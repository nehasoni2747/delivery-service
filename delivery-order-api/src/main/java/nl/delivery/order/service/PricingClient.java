package nl.delivery.order.service;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;
import nl.delivery.order.api.CreateOrderRequest;
import nl.delivery.order.api.PricingEvaluationRequest;
import nl.delivery.order.api.PricingEvaluationResponse;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class PricingClient {
  private static final BigDecimal MAX_STORED_PRICE = new BigDecimal("99999999.99");
  private final RestClient restClient;
  private final CircuitBreaker circuitBreaker;
  private final Retry retry;

  public PricingClient(
      RestClient pricingRestClient, CircuitBreaker pricingCircuitBreaker, Retry pricingRetry) {
    this.restClient = pricingRestClient;
    this.circuitBreaker = pricingCircuitBreaker;
    this.retry = pricingRetry;
  }

  public PricingEvaluationResponse evaluate(CreateOrderRequest request) {
    UUID requestId = UUID.randomUUID();
    var evaluationRequest =
        new PricingEvaluationRequest(
            requestId,
            normalize(request.sender().postalCode()),
            normalize(request.recipient().postalCode()),
            request.parcel().weightInGrams(),
            request.deliveryType().name());
    try {
      return circuitBreaker.executeSupplier(
          () -> retry.executeSupplier(() -> evaluateOnce(evaluationRequest)));
    } catch (CallNotPermittedException exception) {
      throw new RestClientException("Pricing circuit is open", exception);
    }
  }

  private PricingEvaluationResponse evaluateOnce(PricingEvaluationRequest evaluationRequest) {
    var call = restClient.post().uri("/api/v1/pricing/evaluations");
    String correlationId = MDC.get("correlationId");
    if (correlationId != null) {
      call.header("X-Correlation-Id", correlationId);
    }
    PricingEvaluationResponse response;
    try {
      response = call.body(evaluationRequest).retrieve().body(PricingEvaluationResponse.class);
    } catch (RestClientResponseException | ResourceAccessException exception) {
      throw exception;
    } catch (RestClientException exception) {
      throw new InvalidPricingResponseException();
    }
    validate(response, evaluationRequest.requestId());
    if (response.eligible()) {
      return response;
    }
    String code = response.rejectionCode();
    return switch (code) {
      case "WEIGHT_LIMIT_EXCEEDED" ->
          safeRejection(response, code, "The parcel exceeds the supported weight limit.");
      case "SAME_DAY_ROUTE_UNAVAILABLE" ->
          safeRejection(
              response,
              code,
              "Same-day delivery requires origin and destination in the same postal-code area.");
      default ->
          safeRejection(
              response, "DELIVERY_NOT_ELIGIBLE", "The requested delivery is not eligible.");
    };
  }

  private static void validate(PricingEvaluationResponse response, UUID requestId) {
    if (response == null
        || !requestId.equals(response.requestId())
        || response.evaluatedAt() == null
        || response.eligible() == null) {
      throw new InvalidPricingResponseException();
    }
    if (!response.eligible()) {
      if (isBlank(response.rejectionCode())
          || isBlank(response.message())
          || !response.rejectionCode().matches("[A-Z][A-Z0-9_]{0,63}")
          || response.message().length() > 500
          || response.price() != null
          || response.priceComponents() == null
          || !response.priceComponents().isEmpty()) {
        throw new InvalidPricingResponseException();
      }
      return;
    }
    if (response.price() == null
        || !"EUR".equals(response.price().currency())
        || response.price().amount() == null
        || response.priceComponents() == null
        || response.priceComponents().isEmpty()
        || response.rejectionCode() != null
        || response.message() != null) {
      throw new InvalidPricingResponseException();
    }
    try {
      BigDecimal amount = response.price().amount().setScale(2, RoundingMode.UNNECESSARY);
      if (response.priceComponents().stream()
          .anyMatch(
              component ->
                  component == null
                      || isBlank(component.type())
                      || component.amount() == null
                      || component.amount().signum() < 0
                      || component
                              .amount()
                              .setScale(2, RoundingMode.UNNECESSARY)
                              .compareTo(MAX_STORED_PRICE)
                          > 0)) {
        throw new InvalidPricingResponseException();
      }
      BigDecimal componentTotal =
          response.priceComponents().stream()
              .map(PricingEvaluationResponse.PriceComponent::amount)
              .reduce(BigDecimal.ZERO, BigDecimal::add);
      if (amount.signum() < 0
          || amount.compareTo(MAX_STORED_PRICE) > 0
          || amount.compareTo(componentTotal) != 0) {
        throw new InvalidPricingResponseException();
      }
    } catch (ArithmeticException exception) {
      throw new InvalidPricingResponseException();
    }
  }

  private static PricingEvaluationResponse safeRejection(
      PricingEvaluationResponse response, String code, String message) {
    return new PricingEvaluationResponse(
        response.requestId(),
        false,
        null,
        response.priceComponents(),
        code,
        message,
        response.evaluatedAt());
  }

  private static String normalize(String postalCode) {
    return postalCode.replaceAll("\\s", "").toUpperCase(java.util.Locale.ROOT);
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }
}
