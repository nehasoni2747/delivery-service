package nl.delivery.pricing.api;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class PricingControllerTest {
  private static final String CONTRACT = "/openapi/pricing-eligibility-api.yaml";
  @Autowired MockMvc mvc;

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
    assertThat(java.util.UUID.fromString(replaced).version()).isEqualTo(4);
  }

  @Test
  void eligibleResponseMatchesContract() throws Exception {
    mvc.perform(
            post("/api/v1/pricing/evaluations")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                                {"requestId":"7cb82db3-fe9a-49e1-a0f9-fdeae2455869",
                                 "originPostalCode":"1012AB","destinationPostalCode":"5611EM",
                                 "weightInGrams":100,"deliveryType":"STANDARD"}
                                """))
        .andExpect(status().isOk())
        .andExpect(openApi().isValid(CONTRACT));
  }

  @Test
  void returnsBusinessRejectionAsSuccessfulEvaluation() throws Exception {
    mvc.perform(
            post("/api/v1/pricing/evaluations")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                                {"requestId":"7cb82db3-fe9a-49e1-a0f9-fdeae2455869",
                                 "originPostalCode":"1012AB","destinationPostalCode":"5611EM",
                                 "weightInGrams":20001,"deliveryType":"STANDARD"}
                                """))
        .andExpect(status().isOk())
        .andExpect(openApi().isValid(CONTRACT))
        .andExpect(jsonPath("$.eligible").value(false))
        .andExpect(jsonPath("$.rejectionCode").value("WEIGHT_LIMIT_EXCEEDED"));
  }

  @Test
  void reportsInvalidDutchPostalCodeAsProblemDetails() throws Exception {
    mvc.perform(
            post("/api/v1/pricing/evaluations")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                                {"requestId":"7cb82db3-fe9a-49e1-a0f9-fdeae2455869",
                                 "originPostalCode":"AB","destinationPostalCode":"5611EM",
                                 "weightInGrams":100,"deliveryType":"STANDARD"}
                                """))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.title").value("Request validation failed"))
        .andExpect(
            jsonPath("$.errors.originPostalCode")
                .value("must be a valid Dutch postal code, for example 1234 AB"));
  }

  @Test
  void rejectsNumericAndUnsupportedDeliveryTypes() throws Exception {
    String body =
        """
                {"requestId":"7cb82db3-fe9a-49e1-a0f9-fdeae2455869",
                 "originPostalCode":"1012AB","destinationPostalCode":"5611EM",
                 "weightInGrams":100,"deliveryType":%s}
                """;
    for (String type : java.util.List.of("0", "\"0\"", "\"EXPRESS\"")) {
      mvc.perform(
              post("/api/v1/pricing/evaluations")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body.formatted(type)))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.title").value("Invalid request"));
    }
  }

  @Test
  void rejectsFractionalWeightsInsteadOfTruncatingThem() throws Exception {
    String body =
        """
                {"requestId":"7cb82db3-fe9a-49e1-a0f9-fdeae2455869",
                 "originPostalCode":"1012AB","destinationPostalCode":"5611EM",
                 "weightInGrams":%s,"deliveryType":"STANDARD"}
                """;
    for (String weight : java.util.List.of("2000.9", "20000.9")) {
      mvc.perform(
              post("/api/v1/pricing/evaluations")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body.formatted(weight)))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.title").value("Invalid request"));
    }
  }

  @Test
  void rejectsPostalCodesStartingWithZero() throws Exception {
    mvc.perform(
            post("/api/v1/pricing/evaluations")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                                {"requestId":"7cb82db3-fe9a-49e1-a0f9-fdeae2455869",
                                 "originPostalCode":"0123AB","destinationPostalCode":"5611EM",
                                 "weightInGrams":100,"deliveryType":"STANDARD"}
                                """))
        .andExpect(status().isBadRequest());
  }
}
