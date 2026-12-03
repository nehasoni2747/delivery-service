package nl.delivery.order.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
class V1MigrationIT {
  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

  @Test
  void migratesExistingOrdersAndPreservesIdempotencyOutcomes() throws Exception {
    var source =
        new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    var jdbc = new JdbcTemplate(source);
    Flyway.configure().dataSource(source).target("1").load().migrate();
    UUID confirmed = UUID.randomUUID();
    insert(jdbc, confirmed, "confirmed", "CONFIRMED", true);
    insert(jdbc, UUID.randomUUID(), "rejected", "REJECTED", false);
    insert(jdbc, UUID.randomUUID(), "pending", "PRICING_PENDING", false);
    insert(jdbc, UUID.randomUUID(), "unavailable", "PRICING_UNAVAILABLE", false);

    Flyway.configure().dataSource(source).load().migrate();

    assertThat(jdbc.queryForObject("SELECT count(*) FROM delivery_orders", Integer.class))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT price_amount FROM delivery_orders WHERE id = ?",
                java.math.BigDecimal.class,
                confirmed))
        .isEqualByComparingTo("8.95");
    assertThat(
            jdbc.queryForObject(
                "SELECT order_id FROM idempotency_records WHERE idempotency_key = 'confirmed'",
                UUID.class))
        .isEqualTo(confirmed);
    assertThat(
            jdbc.queryForObject(
                "SELECT state FROM idempotency_records WHERE idempotency_key = 'rejected'",
                String.class))
        .isEqualTo("REJECTED");
    assertThat(
            jdbc.queryForObject(
                "SELECT rejection_code FROM idempotency_records WHERE idempotency_key = 'rejected'",
                String.class))
        .isEqualTo("WEIGHT_LIMIT_EXCEEDED");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM idempotency_records WHERE state = 'RETRYABLE_FAILURE'",
                Integer.class))
        .isEqualTo(2);
    try (var connection =
            DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var columns =
            connection.getMetaData().getColumns(null, null, "delivery_orders", "idempotency_key")) {
      assertThat(columns.next()).isFalse();
    }
  }

  private static void insert(
      JdbcTemplate jdbc, UUID id, String key, String status, boolean confirmed) {
    jdbc.update(
        """
                INSERT INTO delivery_orders
                    (id, idempotency_key, request_fingerprint, status, customer_reference, sender_name,
                    sender_postal_code, sender_country_code, recipient_name, recipient_postal_code,
                    recipient_country_code, weight_in_grams, delivery_type, price_amount, price_currency,
                    rejection_code, rejection_message, created_at)
                VALUES (?, ?, ?, ?, 'DEMO', 'Sender', '1012AB', 'NL', 'Recipient', '5611EM', 'NL',
                    500, 'STANDARD', ?, ?, ?, ?, CURRENT_TIMESTAMP)
                """,
        id,
        key,
        "a".repeat(64),
        status,
        confirmed ? new java.math.BigDecimal("8.95") : null,
        confirmed ? "EUR" : null,
        status.equals("REJECTED") ? "WEIGHT_LIMIT_EXCEEDED" : null,
        status.equals("REJECTED") ? "The maximum supported parcel weight is 20000 grams." : null);
  }
}
