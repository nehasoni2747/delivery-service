package nl.delivery.order.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import nl.delivery.order.api.CreateOrderRequest;
import nl.delivery.order.domain.DeliveryType;
import org.junit.jupiter.api.Test;

class RequestFingerprintTest {
  private final RequestFingerprint fingerprint = new RequestFingerprint(new ObjectMapper());

  @Test
  void canonicalizesPostalCodesButDistinguishesChangedContent() {
    var original = request("1012 AB", 500);
    assertThat(fingerprint.of(original)).isEqualTo(fingerprint.of(request("1012ab", 500)));
    assertThat(fingerprint.of(original)).isNotEqualTo(fingerprint.of(request("1012AB", 501)));
    assertThat(fingerprint.of(original)).hasSize(64);
  }

  private static CreateOrderRequest request(String postalCode, int weight) {
    return new CreateOrderRequest(
        "DEMO",
        new CreateOrderRequest.Party("Sender", postalCode, "NL"),
        new CreateOrderRequest.Party("Recipient", "5611EM", "NL"),
        new CreateOrderRequest.Parcel(weight),
        DeliveryType.STANDARD);
  }
}
