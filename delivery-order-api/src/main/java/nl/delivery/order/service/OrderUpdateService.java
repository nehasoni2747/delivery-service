package nl.delivery.order.service;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import nl.delivery.order.api.CreateOrderRequest;
import nl.delivery.order.api.PricingEvaluationResponse;
import nl.delivery.order.domain.DeliveryOrder;
import nl.delivery.order.persistence.DeliveryOrderEntity;
import nl.delivery.order.persistence.DeliveryOrderRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderUpdateService {
  private final DeliveryOrderRepository repository;
  private final JdbcTemplate jdbc;
  private final Clock clock;

  public OrderUpdateService(DeliveryOrderRepository repository, JdbcTemplate jdbc, Clock clock) {
    this.repository = repository;
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @Transactional
  public DeliveryOrder confirm(
      String key, UUID token, CreateOrderRequest request, PricingEvaluationResponse evaluation) {
    var order =
        new DeliveryOrder(
            UUID.randomUUID(),
            request.customerReference(),
            party(request.sender()),
            party(request.recipient()),
            request.parcel().weightInGrams(),
            request.deliveryType(),
            evaluation.price().amount(),
            evaluation.price().currency(),
            evaluation.priceComponents().stream()
                .map(
                    component ->
                        new DeliveryOrder.PriceComponent(component.type(), component.amount()))
                .toList(),
            clock.instant().truncatedTo(ChronoUnit.MICROS));
    repository.saveAndFlush(new DeliveryOrderEntity(order));
    int updated =
        jdbc.update(
            """
                UPDATE idempotency_records SET state = 'COMPLETED', order_id = ?, claim_token = NULL,
                    lease_expires_at = NULL, updated_at = CURRENT_TIMESTAMP
                WHERE idempotency_key = ? AND state = 'IN_PROGRESS' AND claim_token = ?
                """,
            order.id(),
            key,
            token);
    if (updated != 1) throw new LostClaimException();
    return order;
  }

  private static DeliveryOrder.Party party(CreateOrderRequest.Party party) {
    String postalCode = party.postalCode().replaceAll("\\s", "").toUpperCase(java.util.Locale.ROOT);
    return new DeliveryOrder.Party(party.name(), postalCode, party.countryCode());
  }

  @Transactional
  public void reject(String key, UUID token, String code, String message) {
    int updated =
        jdbc.update(
            """
                UPDATE idempotency_records SET state = 'REJECTED', rejection_code = ?, rejection_message = ?,
                    claim_token = NULL, lease_expires_at = NULL, updated_at = CURRENT_TIMESTAMP
                WHERE idempotency_key = ? AND state = 'IN_PROGRESS' AND claim_token = ?
                """,
            code,
            message,
            key,
            token);
    if (updated != 1) throw new LostClaimException();
  }

  @Transactional
  public void markRetryable(String key, UUID token) {
    int updated =
        jdbc.update(
            """
                UPDATE idempotency_records SET state = 'RETRYABLE_FAILURE', claim_token = NULL,
                    lease_expires_at = NULL, updated_at = CURRENT_TIMESTAMP
                WHERE idempotency_key = ? AND state = 'IN_PROGRESS' AND claim_token = ?
                """,
            key,
            token);
    if (updated != 1) throw new LostClaimException();
  }
}
