# ADR 003: Interpret base-price table as authoritative

**Status:** Accepted

Calculate price as the published delivery-type base price plus the weight tier and, once per route, the urban surcharge when either postal code is in 1000AA–1099ZZ. The assignment's sample component breakdown does not agree with its base-price table; use the table, make every component explicit, and document the choice. Use `BigDecimal` throughout and store confirmed amounts at scale two.

The published values are the defaults, not hardcoded rules. Validated `tariff` configuration supplies base prices, maximum weight, ascending upper-inclusive weight bands and the urban area and surcharge. Separate eligibility and price-component rules consume the configuration. Startup rejects missing, negative, over-precision, unordered or incomplete tariffs. A change to deployment configuration requires a pricing service restart; it does not change historical order prices.
