package nl.delivery.order.service;

import java.net.URI;
import java.time.ZoneId;
import java.util.UUID;
import nl.delivery.order.api.CreateOrderRequest;
import nl.delivery.order.api.OrderResponse;
import nl.delivery.order.domain.DeliveryOrder;
import nl.delivery.order.persistence.DeliveryOrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

@Service
public class OrderApplicationService {
  private static final Logger log = LoggerFactory.getLogger(OrderApplicationService.class);
  private static final ZoneId AMSTERDAM = ZoneId.of("Europe/Amsterdam");
  private final DeliveryOrderRepository repository;
  private final OrderClaimService claimService;
  private final OrderUpdateService updateService;
  private final RequestFingerprint fingerprint;
  private final PricingClient pricingClient;

  public OrderApplicationService(
      DeliveryOrderRepository repository,
      OrderClaimService claimService,
      OrderUpdateService updateService,
      RequestFingerprint fingerprint,
      PricingClient pricingClient) {
    this.repository = repository;
    this.claimService = claimService;
    this.updateService = updateService;
    this.fingerprint = fingerprint;
    this.pricingClient = pricingClient;
  }

  public enum Outcome {
    CREATED,
    REPLAY,
    IN_PROGRESS,
    REJECTED,
    UNAVAILABLE,
    INTEGRATION_FAILURE
  }

  public record CreationResult(
      Outcome outcome, OrderResponse response, String code, String message) {}

  public CreationResult create(String key, CreateOrderRequest request) {
    if (key == null || key.isBlank() || key.length() > 100)
      throw new InvalidIdempotencyKeyException();
    var claim = claimService.claim(key, fingerprint.of(request));
    switch (claim.type()) {
      case COMPLETED:
        return new CreationResult(Outcome.REPLAY, get(claim.orderId()), null, null);
      case REJECTED:
        return new CreationResult(
            Outcome.REJECTED, null, claim.rejectionCode(), claim.rejectionMessage());
      case IN_PROGRESS:
        return new CreationResult(Outcome.IN_PROGRESS, null, null, null);
      case ACQUIRED:
        break;
    }

    try {
      var evaluation = pricingClient.evaluate(request);
      if (!evaluation.eligible()) {
        updateService.reject(key, claim.token(), evaluation.rejectionCode(), evaluation.message());
        log.atInfo()
            .addKeyValue("event", "order_rejected")
            .addKeyValue("pricingRequestId", evaluation.requestId())
            .log("Order rejected");
        return new CreationResult(
            Outcome.REJECTED, null, evaluation.rejectionCode(), evaluation.message());
      }
      DeliveryOrder order = updateService.confirm(key, claim.token(), request, evaluation);
      log.atInfo()
          .addKeyValue("event", "order_evaluated")
          .addKeyValue("orderId", order.id())
          .addKeyValue("pricingRequestId", evaluation.requestId())
          .log("Order confirmed");
      return new CreationResult(Outcome.CREATED, toResponse(order), null, null);
    } catch (RestClientException | InvalidPricingResponseException exception) {
      try {
        updateService.markRetryable(key, claim.token());
      } catch (LostClaimException lost) {
        log.atWarn()
            .addKeyValue("event", "idempotency_claim_lost")
            .log("Pricing claim was superseded");
        return new CreationResult(Outcome.IN_PROGRESS, null, null, null);
      }
      boolean integrationFailure =
          exception instanceof HttpClientErrorException
              || exception instanceof InvalidPricingResponseException;
      log.atWarn()
          .addKeyValue(
              "event", integrationFailure ? "pricing_integration_failure" : "pricing_unavailable")
          .addKeyValue("failureType", exception.getClass().getSimpleName())
          .log("Pricing evaluation failed");
      if (integrationFailure) {
        return new CreationResult(
            Outcome.INTEGRATION_FAILURE,
            null,
            "PRICING_INTEGRATION_ERROR",
            "The pricing service returned an unexpected response.");
      }
      return new CreationResult(
          Outcome.UNAVAILABLE,
          null,
          "PRICING_UNAVAILABLE",
          "The pricing service could not evaluate this order.");
    } catch (LostClaimException exception) {
      log.atWarn()
          .addKeyValue("event", "idempotency_claim_lost")
          .log("Pricing claim was superseded");
      return new CreationResult(Outcome.IN_PROGRESS, null, null, null);
    }
  }

  public OrderResponse get(UUID id) {
    return toResponse(repository.findById(id).orElseThrow(OrderNotFoundException::new).toDomain());
  }

  public static URI location(UUID id) {
    return URI.create("/api/v1/delivery-orders/" + id);
  }

  private static OrderResponse toResponse(DeliveryOrder order) {
    return new OrderResponse(
        order.id(),
        order.customerReference(),
        "CONFIRMED",
        new OrderResponse.Price(order.priceAmount(), order.priceCurrency()),
        order.priceComponents().stream()
            .map(
                component -> new OrderResponse.PriceComponent(component.type(), component.amount()))
            .toList(),
        null,
        null,
        order.createdAt().atZone(AMSTERDAM).toOffsetDateTime());
  }
}
