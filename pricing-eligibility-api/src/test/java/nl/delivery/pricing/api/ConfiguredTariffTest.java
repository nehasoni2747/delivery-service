package nl.delivery.pricing.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "tariff.max-weight-grams=25000",
      "tariff.weight-bands[0].up-to-grams=25000",
      "tariff.weight-bands[0].surcharge=2.00",
      "tariff.base-prices.STANDARD=7.00"
    })
@AutoConfigureMockMvc
class ConfiguredTariffTest {
  @Autowired MockMvc mvc;

  @Test
  void appliesConfiguredPriceAndWeightLimit() throws Exception {
    String request =
        """
                {"requestId":"7cb82db3-fe9a-49e1-a0f9-fdeae2455869",
                 "originPostalCode":"5611EM","destinationPostalCode":"5611EM",
                 "weightInGrams":%s,"deliveryType":"STANDARD"}
                """;
    mvc.perform(
            post("/api/v1/pricing/evaluations")
                .contentType(MediaType.APPLICATION_JSON)
                .content(request.formatted(25000)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.eligible").value(true))
        .andExpect(jsonPath("$.price.amount").value(9.00));
    mvc.perform(
            post("/api/v1/pricing/evaluations")
                .contentType(MediaType.APPLICATION_JSON)
                .content(request.formatted(25001)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.eligible").value(false))
        .andExpect(
            jsonPath("$.message").value("The maximum supported parcel weight is 25000 grams."));
  }
}
