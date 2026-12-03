package nl.delivery.order.service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import nl.delivery.order.persistence.IdempotencyState;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderClaimService {
  private static final Duration CLAIM_LEASE = Duration.ofSeconds(30);
  private final JdbcTemplate jdbc;

  public OrderClaimService(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public enum ClaimType {
    ACQUIRED,
    COMPLETED,
    REJECTED,
    IN_PROGRESS
  }

  public record Claim(
      ClaimType type, UUID token, UUID orderId, String rejectionCode, String rejectionMessage) {}

  private record ExistingClaim(
      String fingerprint,
      IdempotencyState state,
      UUID orderId,
      String rejectionCode,
      String rejectionMessage) {}

  @Transactional
  public Claim claim(String key, String fingerprint) {
    Instant now = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP", Timestamp.class).toInstant();
    UUID token = UUID.randomUUID();
    int inserted =
        jdbc.update(
            """
                INSERT INTO idempotency_records
                    (idempotency_key, request_fingerprint, state, claim_token, lease_expires_at, created_at, updated_at)
                VALUES (?, ?, 'IN_PROGRESS', ?, ?, ?, ?) ON CONFLICT DO NOTHING
                """,
            key,
            fingerprint,
            token,
            Timestamp.from(now.plus(CLAIM_LEASE)),
            Timestamp.from(now),
            Timestamp.from(now));
    if (inserted == 1) return new Claim(ClaimType.ACQUIRED, token, null, null, null);

    ExistingClaim existing = findExisting(key);
    if (!existing.fingerprint().equals(fingerprint)) throw new IdempotencyConflictException();
    if (existing.state() == IdempotencyState.COMPLETED
        || existing.state() == IdempotencyState.REJECTED) {
      return replay(existing);
    }

    int reclaimed =
        jdbc.update(
            """
                UPDATE idempotency_records SET state = 'IN_PROGRESS', claim_token = ?, lease_expires_at = ?,
                    updated_at = ?, rejection_code = NULL, rejection_message = NULL
                WHERE idempotency_key = ? AND request_fingerprint = ?
                    AND (state = 'RETRYABLE_FAILURE' OR (state = 'IN_PROGRESS' AND lease_expires_at <= ?))
                """,
            token,
            Timestamp.from(now.plus(CLAIM_LEASE)),
            Timestamp.from(now),
            key,
            fingerprint,
            Timestamp.from(now));
    if (reclaimed == 1) return new Claim(ClaimType.ACQUIRED, token, null, null, null);

    existing = findExisting(key);
    if (!existing.fingerprint().equals(fingerprint)) throw new IdempotencyConflictException();
    return replay(existing);
  }

  private Claim replay(ExistingClaim existing) {
    return switch (existing.state()) {
      case COMPLETED -> new Claim(ClaimType.COMPLETED, null, existing.orderId(), null, null);
      case REJECTED ->
          new Claim(
              ClaimType.REJECTED,
              null,
              null,
              existing.rejectionCode(),
              existing.rejectionMessage());
      case IN_PROGRESS, RETRYABLE_FAILURE ->
          new Claim(ClaimType.IN_PROGRESS, null, null, null, null);
    };
  }

  private ExistingClaim findExisting(String key) {
    return jdbc.queryForObject(
        """
                SELECT request_fingerprint, state, order_id, rejection_code, rejection_message
                FROM idempotency_records WHERE idempotency_key = ?
                """,
        (row, index) ->
            new ExistingClaim(
                row.getString("request_fingerprint"),
                IdempotencyState.valueOf(row.getString("state")),
                row.getObject("order_id", UUID.class),
                row.getString("rejection_code"),
                row.getString("rejection_message")),
        key);
  }
}
