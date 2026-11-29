package nl.delivery.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import nl.delivery.order.domain.DeliveryType;
import nl.delivery.order.persistence.DeliveryOrder;
import nl.delivery.order.persistence.DeliveryOrderRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PostgresHttpIntegrationIT {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final AtomicInteger PRICING_CALLS = new AtomicInteger();
    private static final AtomicInteger PRICING_STATUS = new AtomicInteger(200);
    private static final AtomicInteger PRICING_DELAY_MS = new AtomicInteger();
    private static final AtomicBoolean PRICING_REJECTS = new AtomicBoolean();
    private static final AtomicReference<String> PRICING_BASE = new AtomicReference<>("6.95");
    private static final java.util.concurrent.ExecutorService PRICING_THREADS = Executors.newCachedThreadPool();
    private static final HttpServer PRICING = startPricingStub();

    private static final String ORDER = """
            {"customerReference":"DEMO-ORDER-001",
             "sender":{"name":"Sender Example","postalCode":"1012 AB","countryCode":"NL"},
             "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
             "parcel":{"weightInGrams":2750},"deliveryType":"NEXT_DAY"}
            """;

    @Autowired TestRestTemplate http;
    @SpyBean DeliveryOrderRepository repository;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JdbcTemplate jdbc;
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
        repository.deleteAll();
        PRICING_CALLS.set(0);
        PRICING_STATUS.set(200);
        PRICING_DELAY_MS.set(0);
        PRICING_REJECTS.set(false);
        PRICING_BASE.set("6.95");
    }

    @AfterAll
    static void stopPricingStub() {
        PRICING.stop(0);
        PRICING_THREADS.shutdownNow();
    }

    @Test
    void realHttpCallPersistsMigratedOrderAndReplaysIt() {
        assertThat(jdbc.queryForObject(
                "select count(*) from flyway_schema_history where version = '1' and success = true",
                Integer.class)).isEqualTo(1);

        var first = create("http-order", ORDER);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(first.getBody()).isNotNull();
        assertThat(first.getBody().status()).isEqualTo("CONFIRMED");
        assertThat(first.getBody().price().amount()).isEqualByComparingTo("8.95");

        var replay = create("http-order", ORDER);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getBody()).isNotNull();
        assertThat(replay.getBody().orderId()).isEqualTo(first.getBody().orderId());
        assertThat(PRICING_CALLS.get()).isEqualTo(1);

        PRICING_BASE.set("16.95");
        var newOrder = create("new-price", ORDER);
        assertThat(newOrder.getBody()).isNotNull();
        assertThat(newOrder.getBody().price().amount()).isEqualByComparingTo("18.95");
        var fetched = http.getForEntity(url() + "/" + first.getBody().orderId(), OrderResponse.class);
        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fetched.getBody()).isNotNull();
        assertThat(fetched.getBody().price().amount()).isEqualByComparingTo("8.95");
        assertThat(repository.count()).isEqualTo(2);

        var conflict = create("http-order", ORDER.replace("2750", "2751"));
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(PRICING_CALLS.get()).isEqualTo(2);
    }

    @Test
    void concurrentHttpRequestsRecoverFromARealUniqueConstraintRace() throws Exception {
        var barrier = new CyclicBarrier(2);
        var lookups = new AtomicInteger();
        doAnswer(invocation -> {
            var ids = jdbc.query("select id from delivery_orders where idempotency_key = ?",
                    (row, index) -> row.getObject("id", UUID.class), "concurrent-http");
            var result = ids.isEmpty() ? java.util.Optional.<DeliveryOrder>empty()
                    : repository.findById(ids.getFirst());
            if (lookups.incrementAndGet() <= 2) await(barrier);
            return result;
        }).when(repository).findByIdempotencyKey(eq("concurrent-http"));
        var executor = Executors.newFixedThreadPool(2);
        try {
            var one = executor.submit(() -> create("concurrent-http", ORDER));
            var two = executor.submit(() -> create("concurrent-http", ORDER));
            var first = one.get(15, TimeUnit.SECONDS);
            var second = two.get(15, TimeUnit.SECONDS);
            assertThat(java.util.List.of(first.getStatusCode(), second.getStatusCode()))
                    .containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.OK);
            assertThat(first.getBody()).isNotNull();
            assertThat(second.getBody()).isNotNull();
            assertThat(first.getBody().orderId()).isEqualTo(second.getBody().orderId());
            assertThat(repository.count()).isEqualTo(1);
            assertThat(PRICING_CALLS.get()).isEqualTo(1);
            var conflict = create("concurrent-http", ORDER.replace("2750", "2751"));
            assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void competingTransactionsCannotInsertTheSameKey() throws Exception {
        var barrier = new CyclicBarrier(2);
        var request = new CreateOrderRequest("DEMO-RACE",
                new CreateOrderRequest.Party("Sender Example", "1012AB", "NL"),
                new CreateOrderRequest.Party("Recipient Example", "5611EM", "NL"),
                new CreateOrderRequest.Parcel(500), DeliveryType.STANDARD);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var tasks = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 2; i++) {
                tasks.add(executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    assertThat(repository.findByIdempotencyKey("race-key")).isEmpty();
                    await(barrier);
                    repository.saveAndFlush(new DeliveryOrder(
                            "race-key", "a".repeat(64), request, Instant.now()));
                })));
            }
            int successful = 0;
            int conflicts = 0;
            for (var task : tasks) {
                try {
                    task.get(10, TimeUnit.SECONDS);
                    successful++;
                } catch (ExecutionException exception) {
                    assertThat(exception.getCause()).isInstanceOf(DataIntegrityViolationException.class);
                    conflicts++;
                }
            }
            assertThat(successful).isEqualTo(1);
            assertThat(conflicts).isEqualTo(1);
            assertThat(repository.count()).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void serverErrorAndTimeoutArePersistedWithoutRetryOrConfirmation() {
        PRICING_STATUS.set(500);
        var error = create("server-error", ORDER);
        assertUnavailable(error);
        assertThat(PRICING_CALLS.get()).isEqualTo(1);

        PRICING_STATUS.set(200);
        PRICING_DELAY_MS.set(2500);
        var timeout = create("timeout", ORDER);
        assertUnavailable(timeout);
        assertThat(PRICING_CALLS.get()).isEqualTo(2);
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    void validationAndBusinessRejectionsDoNotRetryPricing() {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", "invalid-order");
        var invalid = http.postForEntity(url(),
                new HttpEntity<>(ORDER.replace("2750", "0"), headers), String.class);
        assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(PRICING_CALLS.get()).isZero();

        PRICING_REJECTS.set(true);
        var rejected = create("rejected-order", ORDER);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(rejected.getBody()).isNotNull();
        assertThat(rejected.getBody().status()).isEqualTo("REJECTED");
        assertThat(rejected.getBody().rejectionCode()).isEqualTo("WEIGHT_LIMIT_EXCEEDED");
        assertThat(PRICING_CALLS.get()).isEqualTo(1);
    }

    private void assertUnavailable(ResponseEntity<OrderResponse> result) {
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(result.getBody()).isNotNull();
        assertThat(result.getBody().status()).isEqualTo("PRICING_UNAVAILABLE");
        assertThat(result.getBody().price()).isNull();
        var stored = repository.findById(result.getBody().orderId()).orElseThrow();
        assertThat(stored.getStatus().name()).isEqualTo("PRICING_UNAVAILABLE");
    }

    private ResponseEntity<OrderResponse> create(String key, String body) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", key);
        return http.postForEntity(url(), new HttpEntity<>(body, headers), OrderResponse.class);
    }

    private String url() {
        return "http://localhost:" + port + "/api/v1/delivery-orders";
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (Exception exception) {
            throw new IllegalStateException("Competing transactions did not reach the barrier", exception);
        }
    }

    private static HttpServer startPricingStub() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(PRICING_THREADS);
            server.createContext("/api/v1/pricing/evaluations", exchange -> {
                PRICING_CALLS.incrementAndGet();
                int delay = PRICING_DELAY_MS.get();
                try {
                    String id = JSON.readTree(exchange.getRequestBody()).get("requestId").asText();
                    if (delay > 0) {
                        Thread.sleep(delay);
                    }
                    int status = PRICING_STATUS.get();
                    String body = status != 200 ? "{}" : PRICING_REJECTS.get() ? """
                            {"requestId":"%s","eligible":false,"rejectionCode":"WEIGHT_LIMIT_EXCEEDED",
                             "message":"The maximum supported parcel weight is 20000 grams.",
                             "priceComponents":[],"evaluatedAt":"2026-11-25T10:00:00Z"}
                            """.formatted(id) : """
                            {"requestId":"%s","eligible":true,
                             "price":{"amount":%s,"currency":"EUR"},
                             "priceComponents":[{"type":"BASE_PRICE","amount":%s},
                               {"type":"WEIGHT_SURCHARGE","amount":1.00},
                               {"type":"URBAN_AREA_SURCHARGE","amount":1.00}],
                             "evaluatedAt":"2026-11-25T10:00:00Z"}
                            """.formatted(id, new java.math.BigDecimal(PRICING_BASE.get())
                                    .add(new java.math.BigDecimal("2.00")), PRICING_BASE.get());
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
