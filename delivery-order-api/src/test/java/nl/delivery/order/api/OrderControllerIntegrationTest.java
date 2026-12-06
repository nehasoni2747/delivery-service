package nl.delivery.order.api;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import nl.delivery.order.persistence.DeliveryOrderRepository;
import nl.delivery.order.service.PricingClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:orders;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.driver-class-name=org.h2.Driver",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect"
    })
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class OrderControllerIntegrationTest {
  private static final String CONTRACT = "/openapi/delivery-order-api.yaml";
  @Autowired MockMvc mvc;
  @Autowired DeliveryOrderRepository repository;
  @Autowired JdbcTemplate jdbc;
  @MockitoBean PricingClient pricingClient;

  @BeforeEach
  void clearOrders() {
    jdbc.update("DELETE FROM idempotency_records");
    repository.deleteAll();
  }

  @Test
  void acceptsUuidCorrelationIdsAndReplacesOtherValues() throws Exception {
    String id = "7cb82db3-fe9a-49e1-a0f9-fdeae2455869";
    mvc.perform(get("/actuator/health").header("X-Correlation-Id", id))
        .andExpect(header().string("X-Correlation-Id", id));
    String replaced =
        mvc.perform(get("/actuator/health").header("X-Correlation-Id", "private-value"))
            .andReturn()
            .getResponse()
            .getHeader("X-Correlation-Id");
    assertThat(replaced).isNotEqualTo("private-value");
    assertThat(UUID.fromString(replaced).version()).isEqualTo(4);
  }

  @Test
  void rejectsPostalCodeStartingWithZero() throws Exception {
    mvc.perform(
            post("/api/v1/delivery-orders")
                .header("Idempotency-Key", "zero-postcode")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
            {"customerReference":"DEMO","sender":{"name":"Sender","postalCode":"0123AB","countryCode":"NL"},
             "recipient":{"name":"Recipient","postalCode":"5611EM","countryCode":"NL"},
             "parcel":{"weightInGrams":500},"deliveryType":"STANDARD"}
            """))
        .andExpect(status().isBadRequest());
  }

  @Test
  void rejectsWhitespaceOnlyNamesAndLongIdempotencyKeys() throws Exception {
    String body =
        """
        {"customerReference":"DEMO","sender":{"name":"   ","postalCode":"1012AB","countryCode":"NL"},
         "recipient":{"name":"Recipient","postalCode":"5611EM","countryCode":"NL"},
         "parcel":{"weightInGrams":500},"deliveryType":"STANDARD"}
        """;
    mvc.perform(
            post("/api/v1/delivery-orders")
                .header("Idempotency-Key", "blank-name")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors['sender.name']").exists());
    mvc.perform(
            post("/api/v1/delivery-orders")
                .header("Idempotency-Key", "x".repeat(101))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.replace("   ", "Sender")))
        .andExpect(status().isBadRequest());
  }

  @Test
  void replacesInvalidCorrelationIdOnOrderRequests() throws Exception {
    when(pricingClient.evaluate(any()))
        .thenReturn(
            new PricingEvaluationResponse(
                UUID.randomUUID(),
                true,
                new PricingEvaluationResponse.Price(new BigDecimal("4.95"), "EUR"),
                List.of(
                    new PricingEvaluationResponse.PriceComponent(
                        "BASE_PRICE", new BigDecimal("4.95"))),
                null,
                null,
                OffsetDateTime.now()));
    var response =
        mvc.perform(
                post("/api/v1/delivery-orders")
                    .header("Idempotency-Key", "bad-correlation")
                    .header("X-Correlation-Id", "not-a-uuid")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
            {"customerReference":"DEMO","sender":{"name":"Sender","postalCode":"1012AB","countryCode":"NL"},
             "recipient":{"name":"Recipient","postalCode":"5611EM","countryCode":"NL"},
             "parcel":{"weightInGrams":500},"deliveryType":"STANDARD"}
            """))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse();
    assertThat(UUID.fromString(response.getHeader("X-Correlation-Id")).version()).isEqualTo(4);
  }

  @Test
  void doesNotLogOrderPersonalDataOrIdempotencyKey(CapturedOutput output) throws Exception {
    when(pricingClient.evaluate(any()))
        .thenAnswer(
            invocation ->
                new PricingEvaluationResponse(
                    UUID.randomUUID(),
                    true,
                    new PricingEvaluationResponse.Price(new BigDecimal("4.95"), "EUR"),
                    List.of(
                        new PricingEvaluationResponse.PriceComponent(
                            "BASE_PRICE", new BigDecimal("4.95"))),
                    null,
                    null,
                    OffsetDateTime.now()));
    mvc.perform(
            post("/api/v1/delivery-orders")
                .header("Idempotency-Key", "sensitive-private-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
            {"customerReference":"private-reference","sender":{"name":"Private Sender","postalCode":"1234AB","countryCode":"NL"},
             "recipient":{"name":"Private Recipient","postalCode":"5611EM","countryCode":"NL"},
             "parcel":{"weightInGrams":500},"deliveryType":"STANDARD"}
            """))
        .andExpect(status().isCreated());
    assertThat(output.getOut())
        .doesNotContain(
            "sensitive-private-key",
            "private-reference",
            "Private Sender",
            "Private Recipient",
            "1234AB",
            "5611EM");
  }

  @Test
  void persistsOrderAndReturnsIdempotentReplay() throws Exception {
    when(pricingClient.evaluate(any()))
        .thenAnswer(
            invocation -> {
              return new PricingEvaluationResponse(
                  java.util.UUID.randomUUID(),
                  true,
                  new PricingEvaluationResponse.Price(new BigDecimal("4.95"), "EUR"),
                  List.of(
                      new PricingEvaluationResponse.PriceComponent(
                          "BASE_PRICE", new BigDecimal("4.95"))),
                  null,
                  null,
                  OffsetDateTime.now());
            });
    String request =
        """
                {"customerReference":"DEMO-ORDER-001",
                 "sender":{"name":"Sender Example","postalCode":"1012 AB","countryCode":"NL"},
                 "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
                 "parcel":{"weightInGrams":500},"deliveryType":"STANDARD"}
                """;

    var first =
        mvc.perform(
                post("/api/v1/delivery-orders")
                    .header("Idempotency-Key", "order-key-1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(request))
            .andExpect(status().isCreated())
            .andExpect(openApi().isValid(CONTRACT))
            .andExpect(header().exists("Location"))
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.price.amount").value(4.95))
            .andExpect(jsonPath("$.priceComponents[0].type").value("BASE_PRICE"))
            .andExpect(jsonPath("$.priceComponents[0].amount").value(4.95))
            .andExpect(jsonPath("$.rejectionCode").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.message").doesNotHaveJsonPath())
            .andReturn();
    String orderId =
        com.jayway.jsonpath.JsonPath.read(first.getResponse().getContentAsString(), "$.orderId");

    mvc.perform(
            post("/api/v1/delivery-orders")
                .header("Idempotency-Key", "order-key-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(request))
        .andExpect(status().isOk())
        .andExpect(openApi().isValid(CONTRACT))
        .andExpect(jsonPath("$.orderId").value(orderId))
        .andExpect(jsonPath("$.priceComponents[0].type").value("BASE_PRICE"))
        .andExpect(jsonPath("$.rejectionCode").doesNotHaveJsonPath())
        .andExpect(jsonPath("$.message").doesNotHaveJsonPath());

    mvc.perform(get("/api/v1/delivery-orders/{id}", orderId))
        .andExpect(status().isOk())
        .andExpect(openApi().isValid(CONTRACT))
        .andExpect(jsonPath("$.status").value("CONFIRMED"))
        .andExpect(jsonPath("$.priceComponents[0].type").value("BASE_PRICE"))
        .andExpect(jsonPath("$.priceComponents[0].amount").value(4.95))
        .andExpect(jsonPath("$.rejectionCode").doesNotHaveJsonPath())
        .andExpect(jsonPath("$.message").doesNotHaveJsonPath());
    verify(pricingClient, times(1)).evaluate(any());
    org.assertj.core.api.Assertions.assertThat(repository.count()).isEqualTo(1);
  }

  @Test
  void rejectsChangedContentForAnExistingIdempotencyKey() throws Exception {
    when(pricingClient.evaluate(any()))
        .thenAnswer(
            invocation -> {
              return new PricingEvaluationResponse(
                  java.util.UUID.randomUUID(),
                  true,
                  new PricingEvaluationResponse.Price(new BigDecimal("4.95"), "EUR"),
                  List.of(
                      new PricingEvaluationResponse.PriceComponent(
                          "BASE_PRICE", new BigDecimal("4.95"))),
                  null,
                  null,
                  OffsetDateTime.now());
            });
    String body =
        """
                {"customerReference":"DEMO-ORDER-001",
                 "sender":{"name":"Sender Example","postalCode":"1012AB","countryCode":"NL"},
                 "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
                 "parcel":{"weightInGrams":500},"deliveryType":"STANDARD"}
                """;

    mvc.perform(
            post("/api/v1/delivery-orders")
                .header("Idempotency-Key", "order-key-2")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isCreated());

    mvc.perform(
            post("/api/v1/delivery-orders")
                .header("Idempotency-Key", "order-key-2")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.replace("500", "501")))
        .andExpect(status().isConflict())
        .andExpect(openApi().isValid(CONTRACT))
        .andExpect(jsonPath("$.title").value("Idempotency conflict"));
  }

  @Test
  void rejectsNumericAndUnsupportedDeliveryTypes() throws Exception {
    String body =
        """
                {"customerReference":"DEMO-ORDER-INVALID",
                 "sender":{"name":"Sender Example","postalCode":"1012AB","countryCode":"NL"},
                 "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
                 "parcel":{"weightInGrams":500},"deliveryType":%s}
                """;
    for (String type : List.of("0", "\"0\"", "\"EXPRESS\"")) {
      mvc.perform(
              post("/api/v1/delivery-orders")
                  .header("Idempotency-Key", "order-key-invalid-type")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body.formatted(type)))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.title").value("Invalid request"));
    }
    org.assertj.core.api.Assertions.assertThat(repository.count()).isZero();
  }

  @Test
  void rejectsFractionalWeightsWithoutCreatingAnOrder() throws Exception {
    String body =
        """
                {"customerReference":"DEMO-ORDER-INVALID",
                 "sender":{"name":"Sender Example","postalCode":"1012AB","countryCode":"NL"},
                 "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
                 "parcel":{"weightInGrams":%s},"deliveryType":"STANDARD"}
                """;
    for (String weight : List.of("2000.9", "20000.9")) {
      mvc.perform(
              post("/api/v1/delivery-orders")
                  .header("Idempotency-Key", "order-key-fractional-weight")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body.formatted(weight)))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.title").value("Invalid request"));
    }
    assertThat(repository.count()).isZero();
    verify(pricingClient, times(0)).evaluate(any());
  }

  @Test
  void reportsInvalidPostalCodeWithReadableValidationMessage() throws Exception {
    mvc.perform(
            post("/api/v1/delivery-orders")
                .header("Idempotency-Key", "order-key-bad-postcode")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                                {"customerReference":"DEMO-ORDER-INVALID-POSTCODE",
                                 "sender":{"name":"Sender Example","postalCode":"AB","countryCode":"NL"},
                                 "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
                                 "parcel":{"weightInGrams":2750},"deliveryType":"NEXT_DAY"}
                                """))
        .andExpect(status().isBadRequest())
        .andExpect(
            jsonPath("$.errors['sender.postalCode']")
                .value("must be a valid Dutch postal code, for example 1234 AB"));
  }

  @Test
  void recordsPricingFailureWithoutConfirmingOrder() throws Exception {
    when(pricingClient.evaluate(any()))
        .thenThrow(new org.springframework.web.client.ResourceAccessException("timeout"))
        .thenReturn(
            new PricingEvaluationResponse(
                UUID.randomUUID(),
                true,
                new PricingEvaluationResponse.Price(new BigDecimal("4.95"), "EUR"),
                List.of(
                    new PricingEvaluationResponse.PriceComponent(
                        "BASE_PRICE", new BigDecimal("4.95"))),
                null,
                null,
                OffsetDateTime.now()));
    String body =
        """
                {"customerReference":"DEMO-ORDER-003",
                 "sender":{"name":"Sender Example","postalCode":"1012AB","countryCode":"NL"},
                 "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
                 "parcel":{"weightInGrams":500},"deliveryType":"STANDARD"}
                """;
    mvc.perform(
            post("/api/v1/delivery-orders")
                .header("Idempotency-Key", "order-key-3")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isServiceUnavailable())
        .andExpect(openApi().isValid(CONTRACT))
        .andExpect(jsonPath("$.code").value("PRICING_UNAVAILABLE"));
    assertThat(repository.count()).isZero();
    mvc.perform(
            post("/api/v1/delivery-orders")
                .header("Idempotency-Key", "order-key-3")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.status").value("CONFIRMED"));
    assertThat(repository.count()).isEqualTo(1);
  }

  @Test
  void recordsInvalidPricingResponseAsIntegrationFailure() throws Exception {
    when(pricingClient.evaluate(any()))
        .thenThrow(new nl.delivery.order.service.InvalidPricingResponseException());
    mvc.perform(
            post("/api/v1/delivery-orders")
                .header("Idempotency-Key", "order-key-invalid-pricing")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                                {"customerReference":"DEMO-ORDER-INVALID-PRICING",
                                 "sender":{"name":"Sender Example","postalCode":"1012AB","countryCode":"NL"},
                                 "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
                                 "parcel":{"weightInGrams":500},"deliveryType":"STANDARD"}
                                """))
        .andExpect(status().isBadGateway())
        .andExpect(openApi().isValid(CONTRACT))
        .andExpect(jsonPath("$.code").value("PRICING_INTEGRATION_ERROR"));
    assertThat(repository.count()).isZero();
  }

  @Test
  void concurrentSameKeyRequestsShareOneOrderAndOnePricingCall() throws Exception {
    var pricingStarted = new CountDownLatch(1);
    var finishPricing = new CountDownLatch(1);
    when(pricingClient.evaluate(any()))
        .thenAnswer(
            invocation -> {
              pricingStarted.countDown();
              if (!finishPricing.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("test pricing wait timed out");
              }
              return new PricingEvaluationResponse(
                  UUID.randomUUID(),
                  true,
                  new PricingEvaluationResponse.Price(new BigDecimal("4.95"), "EUR"),
                  List.of(
                      new PricingEvaluationResponse.PriceComponent(
                          "BASE_PRICE", new BigDecimal("4.95"))),
                  null,
                  null,
                  OffsetDateTime.now());
            });
    String body =
        """
                {"customerReference":"DEMO-CONCURRENT-001",
                 "sender":{"name":"Sender Example","postalCode":"1012AB","countryCode":"NL"},
                 "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
                 "parcel":{"weightInGrams":500},"deliveryType":"STANDARD"}
                """;
    var executor = Executors.newSingleThreadExecutor();
    try {
      var first =
          executor.submit(
              () ->
                  mvc.perform(
                          post("/api/v1/delivery-orders")
                              .header("Idempotency-Key", "order-key-concurrent")
                              .contentType(MediaType.APPLICATION_JSON)
                              .content(body))
                      .andReturn());
      org.assertj.core.api.Assertions.assertThat(pricingStarted.await(5, TimeUnit.SECONDS))
          .isTrue();

      mvc.perform(
              post("/api/v1/delivery-orders")
                  .header("Idempotency-Key", "order-key-concurrent")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body))
          .andExpect(status().isAccepted())
          .andExpect(openApi().isValid(CONTRACT))
          .andExpect(jsonPath("$.status").value("IN_PROGRESS"));
      finishPricing.countDown();
      var firstResult = first.get(5, TimeUnit.SECONDS);
      org.assertj.core.api.Assertions.assertThat(firstResult.getResponse().getStatus())
          .isEqualTo(201);
      verify(pricingClient, times(1)).evaluate(any());
      org.assertj.core.api.Assertions.assertThat(repository.count()).isEqualTo(1);
    } finally {
      finishPricing.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void recordsAndReplaysEligibilityRejectionWithoutCreatingOrder() throws Exception {
    when(pricingClient.evaluate(any()))
        .thenReturn(
            new PricingEvaluationResponse(
                UUID.randomUUID(),
                false,
                null,
                List.of(),
                "WEIGHT_LIMIT_EXCEEDED",
                "The maximum supported parcel weight is 20000 grams.",
                OffsetDateTime.now()));

    String body =
        """
                {"customerReference":"DEMO-ORDER-REJECTED",
                 "sender":{"name":"Sender Example","postalCode":"1012AB","countryCode":"NL"},
                 "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
                 "parcel":{"weightInGrams":20001},"deliveryType":"STANDARD"}
                """;
    for (int i = 0; i < 2; i++)
      mvc.perform(
              post("/api/v1/delivery-orders")
                  .header("Idempotency-Key", "order-key-rejected")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body))
          .andExpect(status().isUnprocessableEntity())
          .andExpect(openApi().isValid(CONTRACT))
          .andExpect(jsonPath("$.code").value("WEIGHT_LIMIT_EXCEEDED"));
    assertThat(repository.count()).isZero();
    verify(pricingClient, times(1)).evaluate(any());
  }
}
