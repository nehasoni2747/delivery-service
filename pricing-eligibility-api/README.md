# Pricing and Eligibility API

A stateless Spring Boot service that evaluates Dutch delivery routes and calculates an itemized EUR price. It is called by the [Delivery Order API](../delivery-order-api/README.md) and can also be used independently.

## Run locally

Prerequisites: Java 21 and Maven. From this directory:

```bash
mvn spring-boot:run
```

The service listens on port `8081` by default; set `SERVER_PORT` to change it. Health: <http://localhost:8081/actuator/health>. For Docker Compose startup alongside the order service, see the [repository README](../README.md).

## Database

This service does not use a database. Tariffs are loaded from [`src/main/resources/application.yml`](src/main/resources/application.yml). PostgreSQL is only required by the order service.

## OpenAPI and Swagger

The contract is [`../docs/openapi/pricing-eligibility-api.yaml`](../docs/openapi/pricing-eligibility-api.yaml). Maven generates the API interface and models from this OpenAPI specification; the controller implements the generated interface.

- Swagger UI: <http://localhost:8081/swagger-ui.html>
- Runtime OpenAPI JSON: <http://localhost:8081/v3/api-docs>
- Endpoint: `POST /api/v1/pricing/evaluations`

The request contains a UUID `requestId`, Dutch origin and destination postal codes, a positive integer `weightInGrams`, and a `deliveryType` of `STANDARD`, `NEXT_DAY`, or `SAME_DAY`. An eligible response contains the price and its components. A business rejection returns HTTP `200` with `eligible: false` and a rejection code; invalid input returns HTTP `400` problem details.

## Tests and coverage

From this directory:

```bash
mvn clean verify
```

Tests cover API contract and validation, correlation IDs, tariff configuration, pricing and eligibility rules, postal-code normalization, weight boundaries, and urban-area surcharges. JaCoCo enforces **90% minimum line coverage**, excluding generated code. The report is `target/site/jacoco/index.html`.

Import [`postman/pricing-eligibility-api.postman_collection.json`](postman/pricing-eligibility-api.postman_collection.json) into Postman for positive and negative API scenarios. Its default `baseUrl` is `http://localhost:8081`; expected prices use the default tariff.

## Rules and extension

The defaults in `application.yml` specify a 20,000 g maximum, base prices per delivery type, weight-band surcharges, and urban areas. Same-day delivery requires the same four-digit postal area. An urban surcharge is applied once per route; if multiple areas match, the highest matching surcharge is used. Change tariff configuration for rate or area updates.

`PricingEvaluationService` runs Spring-managed `EligibilityRule` components in `@Order` sequence and stops on the first rejection. If eligible, it collects and sums the optional components from `PriceComponentRule` components.

To add a rule:

1. Implement `EligibilityRule` to return `Optional.empty()` for a passing request or a `Rejection` with a stable code and message. Alternatively, implement `PriceComponentRule` to return an optional named component using `Money`.
2. Register it with `@Component` and assign an `@Order` relative to the existing rules. Put configurable values in validated `TariffProperties` where appropriate.
3. If adding a new price component type, update the `PriceComponent.type` enum in the OpenAPI contract so the generated response model accepts it. Review the order service's pricing integration for any new rejection-code handling.
4. Add rule and API/policy tests for applicable, non-applicable, and boundary cases, and run `mvn clean verify`.

## Architectural decisions

- **Contract-first:** OpenAPI generates the web interface and models; contract tests check representative responses.
- **Independent rules:** eligibility and pricing components isolate policy from the controller and make rules individually testable.
- **Configuration-driven tariffs:** tariff properties are validated at startup and applied without hardcoding rates in controllers.
- **Exact arithmetic:** the `Money` value object uses `BigDecimal` for price components and totals.
- **Stateless evaluation:** no order state or persistence is owned by this service; business rejections are separate from request validation errors.
