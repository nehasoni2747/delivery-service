package nl.delivery.order.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BothApisIntegrationIT {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");
    private static Process pricing;
    private static int pricingPort;

    @Autowired TestRestTemplate http;
    @LocalServerPort int orderPort;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        startPricing();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("pricing.base-url", () -> "http://localhost:" + pricingPort);
    }

    @AfterAll
    static void stopPricing() throws InterruptedException {
        if (pricing != null) {
            pricing.destroy();
            if (!pricing.waitFor(10, TimeUnit.SECONDS)) {
                pricing.destroyForcibly();
                pricing.waitFor();
            }
        }
    }

    @Test
    void orderApiCallsActualPricingApiAndPersistsTheResult() {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", "both-apis-test");
        var response = http.postForEntity("http://localhost:" + orderPort + "/api/v1/delivery-orders",
                new HttpEntity<>("""
                        {"customerReference":"DEMO-ORDER-001",
                         "sender":{"name":"Sender Example","postalCode":"1012 AB","countryCode":"NL"},
                         "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
                         "parcel":{"weightInGrams":2750},"deliveryType":"NEXT_DAY"}
                        """, headers), OrderResponse.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().status()).isEqualTo("CONFIRMED");
        assertThat(response.getBody().price().amount()).isEqualByComparingTo("8.95");

        var fetched = http.getForEntity("http://localhost:" + orderPort + "/api/v1/delivery-orders/"
                + response.getBody().orderId(), OrderResponse.class);
        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fetched.getBody()).isNotNull();
        assertThat(fetched.getBody().price().amount()).isEqualByComparingTo("8.95");
    }

    private static void startPricing() {
        Path jar = Path.of("../pricing-eligibility-api/target/pricing-eligibility-api-1.0.0.jar")
                .toAbsolutePath().normalize();
        if (!Files.isRegularFile(jar)) {
            throw new IllegalStateException("Build the pricing API jar first; see README integration test instructions");
        }
        try {
            try (var socket = new ServerSocket(0)) {
                pricingPort = socket.getLocalPort();
            }
            pricing = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-jar", jar.toString(), "--server.port=" + pricingPort)
                    .inheritIO().start();
            var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + pricingPort + "/actuator/health"))
                    .timeout(Duration.ofSeconds(1)).GET().build();
            long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (System.nanoTime() < deadline && pricing.isAlive()) {
                try {
                    if (client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) return;
                } catch (IOException ignored) {
                    // The service may still be starting.
                }
                Thread.sleep(250);
            }
            pricing.destroyForcibly();
            throw new IllegalStateException("Pricing API did not become healthy");
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start the pricing API", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            if (pricing != null) pricing.destroyForcibly();
            throw new IllegalStateException("Interrupted while starting the pricing API", exception);
        }
    }
}
