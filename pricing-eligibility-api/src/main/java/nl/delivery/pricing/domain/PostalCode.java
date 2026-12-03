package nl.delivery.pricing.domain;

import java.util.Locale;
import java.util.Objects;

public record PostalCode(String value) {
  public static final String PATTERN = "[1-9][0-9]{3}\\s?[A-Za-z]{2}";

  public PostalCode {
    Objects.requireNonNull(value, "postal code");
    if (!value.matches(PATTERN)) throw new IllegalArgumentException("Invalid Dutch postal code");
    value = value.replaceAll("\\s", "").toUpperCase(Locale.ROOT);
  }

  public int area() {
    return Integer.parseInt(value.substring(0, 4));
  }
}
