package nl.delivery.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import nl.delivery.order.DeliveryOrderApplication;
import nl.delivery.order.domain.DeliveryType;
import nl.delivery.order.persistence.DeliveryOrderRepository;
import nl.delivery.order.service.IdempotencyConflictException;
import nl.delivery.order.service.LostClaimException;
import nl.delivery.order.service.OrderClaimService;
import nl.delivery.order.service.OrderUpdateService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PostgresHttpIntegrationIT {
  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final AtomicInteger PRICING_CALLS = new AtomicInteger();
  private static final AtomicInteger PRICING_STATUS = new AtomicInteger(200);
  private static final AtomicInteger PRICING_TRANSIENT_FAILURES = new AtomicInteger();
  private static final AtomicInteger PRICING_DELAY_MS = new AtomicInteger();
  private static final AtomicReference<String> PRICING_BASE = new AtomicReference<>("6.95");
  private static final java.util.concurrent.ExecutorService PRICING_THREADS =
      Executors.newCachedThreadPool();
  private static final HttpServer PRICING = startPricingStub();
  private static final String ORDER =
      """
            {"customerReference":"DEMO-ORDER-001",
             "sender":{"name":"Sender Example","postalCode":"1012 AB","countryCode":"NL"},
             "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
             "parcel":{"weightInGrams":2750},"deliveryType":"NEXT_DAY"}
            """;

  @Autowired TestRestTemplate http;
  @Autowired DeliveryOrderRepository repository;
  @Autowired OrderClaimService claims;
  @Autowired OrderUpdateService updates;
  @Autowired JdbcTemplate jdbc;
  @Autowired CircuitBreaker pricingCircuitBreaker;
  @LocalServerPort int port;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
    registry.add("pricing.base-url", () -> "http://localhost:" + PRICING.getAddress().getPort());
    registry.add("pricing.response-timeout", () -> "1s");
  }

  @BeforeEach
  void reset() {
    jdbc.update("DELETE FROM idempotency_records");
    repository.deleteAll();
    PRICING_CALLS.set(0);
    PRICING_STATUS.set(200);
    PRICING_TRANSIENT_FAILURES.set(0);
    PRICING_DELAY_MS.set(0);
    PRICING_BASE.set("6.95");
    pricingCircuitBreaker.reset();
  }

  @AfterAll
  static void stopPricingStub() {
    PRICING.stop(0);
    PRICING_THREADS.shutdownNow();
  }

  @Test
  void realHttpPersistsConfirmedOrderAndReplaysOrConflicts() throws Exception {
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE success = true", Integer.class))
        .isEqualTo(4);
    var first = create("http-order", ORDER);
    assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    var order = JSON.readTree(first.getBody());
    assertThat(order.path("price").path("amount").decimalValue()).isEqualByComparingTo("8.95");
    assertThat(order.path("priceComponents")).hasSize(3);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM delivery_order_price_components WHERE order_id = ?",
                Integer.class,
                UUID.fromString(order.path("orderId").asText())))
        .isEqualTo(3);
    var replay = create("http-order", ORDER);
    assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(JSON.readTree(replay.getBody()).path("orderId")).isEqualTo(order.path("orderId"));
    assertThat(JSON.readTree(replay.getBody()).path("priceComponents"))
        .isEqualTo(order.path("priceComponents"));
    assertThat(JSON.readTree(replay.getBody()).path("createdAt"))
        .isEqualTo(order.path("createdAt"));
    assertThat(create("http-order", ORDER.replace("2750", "2751")).getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    assertThat(PRICING_CALLS.get()).isEqualTo(1);
    PRICING_BASE.set("16.95");
    var newOrder = create("new-price", ORDER);
    assertThat(JSON.readTree(newOrder.getBody()).path("price").path("amount").decimalValue())
        .isEqualByComparingTo("18.95");
    var fetched = http.getForEntity(url() + "/" + order.path("orderId").asText(), String.class);
    assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(JSON.readTree(fetched.getBody()).path("price").path("amount").decimalValue())
        .isEqualByComparingTo("8.95");
    assertThat(JSON.readTree(fetched.getBody()).path("priceComponents"))
        .isEqualTo(order.path("priceComponents"));
    assertThat(repository.count()).isEqualTo(2);
  }

  @Test
  void serverErrorAndTimeoutCanBeRetriedWithSameKey() {
    PRICING_STATUS.set(500);
    assertThat(create("server-error", ORDER).getStatusCode())
        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(repository.count()).isZero();
    PRICING_STATUS.set(200);
    assertThat(create("server-error", ORDER).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    PRICING_DELAY_MS.set(2500);
    assertThat(create("timeout", ORDER).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(repository.count()).isEqualTo(1);
    assertThat(PRICING_CALLS.get()).isEqualTo(3);
  }

  @Test
  void unexpectedPricingClientErrorIsNotRetriedAndClaimCanRecover() {
    PRICING_STATUS.set(400);
    var failed = create("client-error", ORDER);
    assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
    assertThat(failed.getBody()).contains("PRICING_INTEGRATION_ERROR");
    assertThat(PRICING_CALLS.get()).isEqualTo(1);
    assertThat(repository.count()).isZero();
    PRICING_STATUS.set(200);
    assertThat(create("client-error", ORDER).getStatusCode()).isEqualTo(HttpStatus.CREATED);
  }

  @Test
  void concurrentDifferentPayloadsCannotBothOwnTheSameKey() throws Exception {
    var barrier = new CyclicBarrier(2);
    var executor = Executors.newFixedThreadPool(2);
    try {
      var one =
          executor.submit(
              () -> {
                barrier.await();
                return create("different-content", ORDER);
              });
      var two =
          executor.submit(
              () -> {
                barrier.await();
                return create("different-content", ORDER.replace("2750", "2751"));
              });
      assertThat(
              List.of(
                  one.get(15, TimeUnit.SECONDS).getStatusCode(),
                  two.get(15, TimeUnit.SECONDS).getStatusCode()))
          .containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.CONFLICT);
      assertThat(PRICING_CALLS.get()).isEqualTo(1);
      assertThat(repository.count()).isEqualTo(1);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void databaseRejectsInvalidOrderAndIdempotencyState() {
    assertThat(create("constraints", ORDER).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    for (String invalid :
        List.of("delivery_type = 'UNKNOWN'", "price_amount = -1", "price_currency = 'USD'")) {
      assertThatThrownBy(() -> jdbc.update("UPDATE delivery_orders SET " + invalid))
          .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }
    assertThatThrownBy(
            () -> jdbc.update("UPDATE idempotency_records SET rejection_code = 'INVALID'"))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    assertThatThrownBy(
            () ->
                jdbc.update(
                    """
                INSERT INTO idempotency_records
                (idempotency_key, request_fingerprint, state, created_at, updated_at)
                VALUES ('bad-rejection', ?, 'REJECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """,
                    "a".repeat(64)))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
  }

  @Test
  void transientGatewayFailureRetriesAndCreatesOnlyOneOrder() {
    PRICING_TRANSIENT_FAILURES.set(1);
    assertThat(create("transient-retry", ORDER).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(PRICING_CALLS.get()).isEqualTo(2);
    assertThat(repository.count()).isEqualTo(1);
    assertThat(create("transient-retry", ORDER).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(PRICING_CALLS.get()).isEqualTo(2);
  }

  @Test
  void openCircuitReturnsUnavailableAndSameKeyRecoversAfterCircuitCloses() {
    pricingCircuitBreaker.transitionToOpenState();
    assertThat(create("open-circuit", ORDER).getStatusCode())
        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(PRICING_CALLS.get()).isZero();
    assertThat(repository.count()).isZero();
    pricingCircuitBreaker.reset();
    assertThat(create("open-circuit", ORDER).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(PRICING_CALLS.get()).isEqualTo(1);
    assertThat(repository.count()).isEqualTo(1);
  }

  @Test
  void concurrentRequestsAcquireOnlyOneNewOrExpiredClaim() throws Exception {
    assertOneOwner("new-claim");
    claims.claim("expired-claim", "a".repeat(64));
    jdbc.update(
        "UPDATE idempotency_records SET lease_expires_at = CURRENT_TIMESTAMP - INTERVAL '1 second' "
            + "WHERE idempotency_key = 'expired-claim'");
    assertOneOwner("expired-claim");
  }

  @Test
  void twoApplicationInstancesShareOneActiveClaim() throws Exception {
    PRICING_DELAY_MS.set(500);
    try (var second =
        new SpringApplicationBuilder(DeliveryOrderApplication.class)
            .run(
                "--server.port=0",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--pricing.base-url=http://localhost:" + PRICING.getAddress().getPort(),
                "--pricing.response-timeout=1s")) {
      int otherPort =
          ((org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext) second)
              .getWebServer()
              .getPort();
      var barrier = new CyclicBarrier(2);
      var executor = Executors.newFixedThreadPool(2);
      try {
        var one =
            executor.submit(
                () -> {
                  barrier.await();
                  return create("two-instances", ORDER);
                });
        var two =
            executor.submit(
                () -> {
                  barrier.await();
                  var headers = new HttpHeaders();
                  headers.setContentType(MediaType.APPLICATION_JSON);
                  headers.set("Idempotency-Key", "two-instances");
                  return new TestRestTemplate()
                      .postForEntity(
                          "http://localhost:" + otherPort + "/api/v1/delivery-orders",
                          new HttpEntity<>(ORDER, headers),
                          String.class);
                });
        assertThat(
                List.of(
                    one.get(15, TimeUnit.SECONDS).getStatusCode(),
                    two.get(15, TimeUnit.SECONDS).getStatusCode()))
            .containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.ACCEPTED);
        assertThat(PRICING_CALLS.get()).isEqualTo(1);
        assertThat(repository.count()).isEqualTo(1);
      } finally {
        executor.shutdownNow();
      }
    }
  }

  private void assertOneOwner(String key) throws Exception {
    var barrier = new CyclicBarrier(2);
    var executor = Executors.newFixedThreadPool(2);
    try {
      var one =
          executor.submit(
              () -> {
                barrier.await();
                return claims.claim(key, "a".repeat(64));
              });
      var two =
          executor.submit(
              () -> {
                barrier.await();
                return claims.claim(key, "a".repeat(64));
              });
      assertThat(
              List.of(one.get(15, TimeUnit.SECONDS).type(), two.get(15, TimeUnit.SECONDS).type()))
          .containsExactlyInAnyOrder(
              OrderClaimService.ClaimType.ACQUIRED, OrderClaimService.ClaimType.IN_PROGRESS);
      assertThatThrownBy(() -> claims.claim(key, "b".repeat(64)))
          .isInstanceOf(IdempotencyConflictException.class);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void staleProcessorCannotConfirmOrRejectAfterLeaseReclaimed() {
    var old = claims.claim("fenced", "a".repeat(64));
    jdbc.update(
        "UPDATE idempotency_records SET lease_expires_at = CURRENT_TIMESTAMP - INTERVAL '1 second' "
            + "WHERE idempotency_key = 'fenced'");
    var replacement = claims.claim("fenced", "a".repeat(64));
    assertThat(replacement.type()).isEqualTo(OrderClaimService.ClaimType.ACQUIRED);
    var request =
        new CreateOrderRequest(
            "DEMO",
            new CreateOrderRequest.Party("Sender", "1012AB", "NL"),
            new CreateOrderRequest.Party("Recipient", "5611EM", "NL"),
            new CreateOrderRequest.Parcel(500),
            DeliveryType.STANDARD);
    var evaluation =
        new PricingEvaluationResponse(
            UUID.randomUUID(),
            true,
            new PricingEvaluationResponse.Price(new BigDecimal("4.95"), "EUR"),
            List.of(),
            null,
            null,
            OffsetDateTime.now());
    assertThatThrownBy(() -> updates.confirm("fenced", old.token(), request, evaluation))
        .isInstanceOf(LostClaimException.class);
    assertThatThrownBy(() -> updates.reject("fenced", old.token(), "SOME_CODE", "Rejected"))
        .isInstanceOf(LostClaimException.class);
    assertThatThrownBy(() -> updates.markRetryable("fenced", old.token()))
        .isInstanceOf(LostClaimException.class);
    assertThat(repository.count()).isZero();
    var saved = updates.confirm("fenced", replacement.token(), request, evaluation);
    assertThat(claims.claim("fenced", "a".repeat(64)).orderId()).isEqualTo(saved.id());
    assertThat(repository.count()).isEqualTo(1);
  }

  private org.springframework.http.ResponseEntity<String> create(String key, String body) {
    var headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    headers.set("Idempotency-Key", key);
    return http.postForEntity(url(), new HttpEntity<>(body, headers), String.class);
  }

  private String url() {
    return "http://localhost:" + port + "/api/v1/delivery-orders";
  }

  private static HttpServer startPricingStub() {
    try {
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.setExecutor(PRICING_THREADS);
      server.createContext(
          "/api/v1/pricing/evaluations",
          exchange -> {
            PRICING_CALLS.incrementAndGet();
            int delay = PRICING_DELAY_MS.get();
            try {
              String id = JSON.readTree(exchange.getRequestBody()).get("requestId").asText();
              if (delay > 0) Thread.sleep(delay);
              int status =
                  PRICING_TRANSIENT_FAILURES.getAndUpdate(value -> Math.max(0, value - 1)) > 0
                      ? 502
                      : PRICING_STATUS.get();
              String base = PRICING_BASE.get();
              String body =
                  status != 200
                      ? "{}"
                      : """
                            {"requestId":"%s","eligible":true,
                             "price":{"amount":%s,"currency":"EUR"},
                             "priceComponents":[{"type":"BASE_PRICE","amount":%s},
                               {"type":"WEIGHT_SURCHARGE","amount":1.00},
                               {"type":"URBAN_AREA_SURCHARGE","amount":1.00}],
                             "evaluatedAt":"2026-11-25T10:00:00Z"}
                            """
                          .formatted(id, new BigDecimal(base).add(new BigDecimal("2.00")), base);
              byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
              exchange.getResponseHeaders().set("Content-Type", "application/json");
              exchange.sendResponseHeaders(status, bytes.length);
              exchange.getResponseBody().write(bytes);
            } catch (InterruptedException exception) {
              Thread.currentThread().interrupt();
              throw new IOException("Pricing stub interrupted", exception);
            } catch (IOException exception) {
              if (delay == 0) throw exception;
            } finally {
              exchange.close();
            }
          });
      server.start();
      return server;
    } catch (IOException exception) {
      throw new IllegalStateException("Could not start pricing test server", exception);
    }
  }
}
