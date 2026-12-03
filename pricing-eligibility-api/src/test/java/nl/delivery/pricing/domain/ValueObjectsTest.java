package nl.delivery.pricing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class ValueObjectsTest {
  @Test
  void moneyPreservesExactCentsAndRejectsInvalidAmounts() {
    assertThat(new Money(new BigDecimal("4.95")).plus(new Money(new BigDecimal("1"))).amount())
        .isEqualTo(new BigDecimal("5.95"));
    assertThatThrownBy(() -> new Money(new BigDecimal("-0.01")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Money(new BigDecimal("1.001")))
        .isInstanceOf(ArithmeticException.class);
  }

  @Test
  void postalCodesAreNormalizedAndRequireNonzeroFirstDigit() {
    assertThat(new PostalCode("1012 ab").value()).isEqualTo("1012AB");
    assertThat(new PostalCode("1012AB").area()).isEqualTo(1012);
    for (String invalid : new String[] {"0000AB", "0123AB", "123AB", "1234ABC"}) {
      assertThatThrownBy(() -> new PostalCode(invalid))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }
}
