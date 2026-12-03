package nl.delivery.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import nl.delivery.order.api.CreateOrderRequest;
import nl.delivery.order.domain.DeliveryType;
import nl.delivery.order.config.PricingResilienceConfiguration;

class PricingClientTest {
    @Test
    void sendsJsonOverHttpAndDeserializesPricingResponse() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = client(builder);
        server.expect(requestTo("http://pricing/api/v1/pricing/evaluations"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(httpRequest -> {
                    var sent = new ObjectMapper().readTree(
                            ((MockClientHttpRequest) httpRequest).getBodyAsBytes());
                    UUID requestId = UUID.fromString(sent.get("requestId").asText());
                    return withSuccess("""
                            {"requestId":"%s","eligible":true,
                             "price":{"amount":4.95,"currency":"EUR"},
                             "priceComponents":[{"type":"BASE_PRICE","amount":4.95}],
                             "evaluatedAt":"2026-11-25T10:00:00Z"}
                            """.formatted(requestId), MediaType.APPLICATION_JSON).createResponse(httpRequest);
                });

        var request = new CreateOrderRequest("DEMO-1",
                new CreateOrderRequest.Party("Sender", "1012 AB", "NL"),
                new CreateOrderRequest.Party("Recipient", "5611EM", "NL"),
                new CreateOrderRequest.Parcel(500), DeliveryType.STANDARD);
        var response = client.evaluate(request);

        assertThat(response.eligible()).isTrue();
        assertThat(response.price().currency()).isEqualTo("EUR");
        server.verify();
    }

    @Test
    void rejectsMalformedPricingResponses() {
        String[] invalidBodies = {
                """
                {"requestId":"%s","rejectionCode":"WEIGHT_LIMIT_EXCEEDED","message":"Rejected",
                 "priceComponents":[],"evaluatedAt":"2026-11-25T10:00:00Z"}
                """,
                """
                {"requestId":"%s","eligible":null,"rejectionCode":"WEIGHT_LIMIT_EXCEEDED",
                 "message":"Rejected","priceComponents":[],"evaluatedAt":"2026-11-25T10:00:00Z"}
                """,
                """
                {"requestId":"%s","eligible":false,"rejectionCode":"$CODE",
                 "message":"Rejected","priceComponents":[],"evaluatedAt":"2026-11-25T10:00:00Z"}
                """.replace("$CODE", "A".repeat(65)),
                """
                {"requestId":"%s","eligible":false,"rejectionCode":"WEIGHT_LIMIT_EXCEEDED",
                 "message":"$MESSAGE","priceComponents":[],"evaluatedAt":"2026-11-25T10:00:00Z"}
                """.replace("$MESSAGE", "A".repeat(501)),
                """
                {"requestId":"%s","eligible":true,"price":{"amount":100000000.00,"currency":"EUR"},
                 "priceComponents":[{"type":"BASE_PRICE","amount":100000000.00}],
                 "evaluatedAt":"2026-11-25T10:00:00Z"}
                """,
                """
                {"requestId":"%s","eligible":true,"price":{"amount":4.95,"currency":"EUR"},
                 "priceComponents":[{"amount":4.95}],"evaluatedAt":"2026-11-25T10:00:00Z"}
                """,
                """
                {"requestId":"%s","eligible":true,"price":{"amount":4.951,"currency":"EUR"},
                 "priceComponents":[{"type":"BASE_PRICE","amount":4.951}],
                 "evaluatedAt":"2026-11-25T10:00:00Z"}
                """,
                """
                {"requestId":"%s","eligible":true,"price":{"amount":4.95,"currency":"EUR"},
                 "priceComponents":[{"type":"BASE_PRICE","amount":4.94}],
                 "evaluatedAt":"2026-11-25T10:00:00Z"}
                """
        };
        for (String body : invalidBodies) {
            assertThatThrownBy(() -> evaluate(body))
                    .as("Response: %s", body)
                    .isInstanceOf(InvalidPricingResponseException.class);
        }
    }

    @Test
    void rejectsNonBooleanEligibilityInsteadOfCoercingIt() {
        for (String value : java.util.List.of("\"false\"", "0")) {
            String body = """
                    {"requestId":"%%s","eligible":%s,"rejectionCode":"WEIGHT_LIMIT_EXCEEDED",
                     "message":"Rejected","priceComponents":[],"evaluatedAt":"2026-11-25T10:00:00Z"}
                    """.formatted(value);
            assertThatThrownBy(() -> evaluate(body))
                    .isInstanceOf(org.springframework.web.client.RestClientException.class);
        }
    }

    @Test
    void replacesUpstreamRejectionMessagesWithSafeLocalMessages() {
        String body = """
                {"requestId":"%s","eligible":false,"rejectionCode":"WEIGHT_LIMIT_EXCEEDED",
                 "message":"Internal host pricing.local and class SecretError",
                 "priceComponents":[],"evaluatedAt":"2026-11-25T10:00:00Z"}
                """;

        var response = evaluate(body);

        assertThat(response.rejectionCode()).isEqualTo("WEIGHT_LIMIT_EXCEEDED");
        assertThat(response.message()).isEqualTo("The maximum supported parcel weight is 20000 grams.");
    }

    @Test
    void mapsUnknownRejectionCodesToGenericClientSafeRejection() {
        String body = """
                {"requestId":"%s","eligible":false,"rejectionCode":"SOME_INTERNAL_DETAIL",
                 "message":"Internal host pricing.local","priceComponents":[],
                 "evaluatedAt":"2026-11-25T10:00:00Z"}
                """;

        var response = evaluate(body);

        assertThat(response.rejectionCode()).isEqualTo("DELIVERY_NOT_ELIGIBLE");
        assertThat(response.message()).isEqualTo("The requested delivery is not eligible.");
    }

    private static nl.delivery.order.api.PricingEvaluationResponse evaluate(String body) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://pricing/api/v1/pricing/evaluations"))
                .andRespond(httpRequest -> {
                    var sent = new ObjectMapper().readTree(
                            ((MockClientHttpRequest) httpRequest).getBodyAsBytes());
                    return withSuccess(body.formatted(sent.get("requestId").asText()),
                            MediaType.APPLICATION_JSON).createResponse(httpRequest);
                });
        var request = new CreateOrderRequest("DEMO-1",
                new CreateOrderRequest.Party("Sender", "1012AB", "NL"),
                new CreateOrderRequest.Party("Recipient", "5611EM", "NL"),
                new CreateOrderRequest.Parcel(500), DeliveryType.STANDARD);
        return client(builder).evaluate(request);
    }

    private static PricingClient client(RestClient.Builder builder) {
        var config = new PricingResilienceConfiguration();
        return new PricingClient(builder.baseUrl("http://pricing").build(),
                config.pricingCircuitBreaker(), config.pricingRetry());
    }
}
