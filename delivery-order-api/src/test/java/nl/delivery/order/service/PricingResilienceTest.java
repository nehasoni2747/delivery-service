package nl.delivery.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.util.ArrayList;
import nl.delivery.order.api.CreateOrderRequest;
import nl.delivery.order.config.PricingResilienceConfiguration;
import nl.delivery.order.domain.DeliveryType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

class PricingResilienceTest {
  private static final String URL = "http://pricing/api/v1/pricing/evaluations";
  private static final ObjectMapper JSON = new ObjectMapper();
  private final CreateOrderRequest request =
      new CreateOrderRequest(
          "DEMO",
          new CreateOrderRequest.Party("Sender", "1012AB", "NL"),
          new CreateOrderRequest.Party("Recipient", "5611EM", "NL"),
          new CreateOrderRequest.Parcel(500),
          DeliveryType.STANDARD);
  private MockRestServiceServer server;
  private CircuitBreaker breaker;
  private PricingClient client;

  @BeforeEach
  void setUp() {
    var builder = RestClient.builder();
    server = MockRestServiceServer.bindTo(builder).build();
    var config = new PricingResilienceConfiguration();
    breaker = config.pricingCircuitBreaker();
    client =
        new PricingClient(
            builder.baseUrl("http://pricing").build(), breaker, config.pricingRetry());
  }

  @Test
  void retriesGatewayFailureOnceWithSameRequestIdAndRecordsOneCall() {
    var ids = new ArrayList<String>();
    server
        .expect(requestTo(URL))
        .andRespond(
            httpRequest -> {
              ids.add(id(httpRequest));
              return withStatus(HttpStatus.BAD_GATEWAY).createResponse(httpRequest);
            });
    server
        .expect(requestTo(URL))
        .andRespond(
            httpRequest -> {
              ids.add(id(httpRequest));
              return success(id(httpRequest)).createResponse(httpRequest);
            });

    assertThat(client.evaluate(request).eligible()).isTrue();
    assertThat(ids).hasSize(2).allMatch(ids.getFirst()::equals);
    assertThat(breaker.getMetrics().getNumberOfBufferedCalls()).isEqualTo(1);
    assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();
    server.verify();
  }

  @Test
  void retriesConnectionRefusalOnceButNotReadTimeoutOrServer500() {
    server.expect(requestTo(URL)).andRespond(withException(new ConnectException("refused")));
    server.expect(requestTo(URL)).andRespond(withException(new ConnectException("refused")));
    assertThatThrownBy(() -> client.evaluate(request)).isInstanceOf(RestClientException.class);
    server.verify();

    setUp();
    server
        .expect(requestTo(URL))
        .andRespond(withException(new HttpConnectTimeoutException("connect timed out")));
    server
        .expect(requestTo(URL))
        .andRespond(withException(new HttpConnectTimeoutException("connect timed out")));
    assertThatThrownBy(() -> client.evaluate(request)).isInstanceOf(RestClientException.class);
    server.verify();

    setUp();
    server
        .expect(requestTo(URL))
        .andRespond(withException(new SocketTimeoutException("read timed out")));
    assertThatThrownBy(() -> client.evaluate(request)).isInstanceOf(RestClientException.class);
    server.verify();

    setUp();
    server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
    assertThatThrownBy(() -> client.evaluate(request)).isInstanceOf(RestClientException.class);
    server.verify();
  }

  @Test
  void doesNotRetryClientErrorOrBusinessRejection() {
    server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.BAD_REQUEST));
    assertThatThrownBy(() -> client.evaluate(request)).isInstanceOf(RestClientException.class);
    assertThat(breaker.getMetrics().getNumberOfBufferedCalls()).isZero();
    server.verify();

    setUp();
    server
        .expect(requestTo(URL))
        .andRespond(
            httpRequest ->
                withSuccess(
                        """
                {"requestId":"%s","eligible":false,"rejectionCode":"WEIGHT_LIMIT_EXCEEDED",
                 "message":"Rejected","priceComponents":[],"evaluatedAt":"2026-11-25T10:00:00Z"}
                """
                            .formatted(id(httpRequest)),
                        MediaType.APPLICATION_JSON)
                    .createResponse(httpRequest));
    assertThat(client.evaluate(request).eligible()).isFalse();
    assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();
    server.verify();
  }

  @Test
  void opensAfterFailuresRejectsCallsAndClosesAfterSuccessfulHalfOpenProbes() {
    server
        .expect(ExpectedCount.times(10), requestTo(URL))
        .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
    for (int i = 0; i < 10; i++) {
      assertThatThrownBy(() -> client.evaluate(request)).isInstanceOf(RestClientException.class);
    }
    assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    assertThatThrownBy(() -> client.evaluate(request))
        .isInstanceOf(RestClientException.class)
        .hasMessage("Pricing circuit is open");
    server.verify();

    breaker.transitionToHalfOpenState();
    server.reset();
    server
        .expect(ExpectedCount.times(3), requestTo(URL))
        .andRespond(httpRequest -> success(id(httpRequest)).createResponse(httpRequest));
    for (int i = 0; i < 3; i++) assertThat(client.evaluate(request).eligible()).isTrue();
    assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    server.verify();
  }

  @Test
  void malformedResponseCountsAsFailureWithoutRetry() {
    server.expect(requestTo(URL)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> client.evaluate(request))
        .isInstanceOf(InvalidPricingResponseException.class);
    assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
    server.verify();
  }

  private static String id(org.springframework.http.client.ClientHttpRequest request)
      throws java.io.IOException {
    return JSON.readTree(((MockClientHttpRequest) request).getBodyAsBytes())
        .get("requestId")
        .asText();
  }

  private static org.springframework.test.web.client.ResponseCreator success(String id) {
    return withSuccess(
        """
                {"requestId":"%s","eligible":true,"price":{"amount":4.95,"currency":"EUR"},
                 "priceComponents":[{"type":"BASE_PRICE","amount":4.95}],
                 "evaluatedAt":"2026-11-25T10:00:00Z"}
                """
            .formatted(id),
        MediaType.APPLICATION_JSON);
  }
}
