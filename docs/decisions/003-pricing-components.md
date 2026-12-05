# ADR 003: Interpret base-price table as authoritative

**Status:** Accepted

Calculate price as the published delivery-type base price plus the weight tier and, once per route, the urban surcharge when either postal code is in a configured urban area (default: 1000AA–1099ZZ). The assignment's sample component breakdown does not agree with its base-price table; use the table, make every component explicit, and document the choice. Use `BigDecimal` throughout and store confirmed amounts at scale two.

The published values are the defaults, not hardcoded rules. Validated `tariff` configuration supplies base prices, maximum weight, ascending upper-inclusive weight bands and one or more urban areas with surcharges. Separate eligibility and price-component rules consume the configuration. Startup rejects missing, negative, over-precision, unordered or incomplete tariffs. A change to deployment configuration requires a pricing service restart; it does not change historical order prices.

The order service stores the returned price components alongside the confirmed order and returns that immutable breakdown on create, idempotent replay and retrieval. Existing orders migrated from older schemas have no breakdown; their confirmed total price remains unchanged.
