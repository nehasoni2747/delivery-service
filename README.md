# Delivery Order and Pricing APIs

This repository contains two Spring Boot services for processing delivery orders:

- **delivery-order-api** (port `8080`) accepts and stores delivery orders, including their pricing breakdown.
- **pricing-eligibility-api** (port `8081`) validates delivery requests, determines eligibility, and calculates prices.

The order service calls the pricing service when creating an order. The pricing service is stateless; PostgreSQL is used by the order service only.

For service-specific setup, rules, tests, and architecture, see the [pricing README](pricing-eligibility-api/README.md) and [order README](delivery-order-api/README.md).

## Run locally

From the repository root, start both services and PostgreSQL with Docker Compose:

```bash
export POSTGRES_PASSWORD='your-local-password'
docker compose up --build
```

The services are available at `http://localhost:8080` and `http://localhost:8081`. To stop them, run `docker compose down`. The database data is stored in the `postgres-data` volume and remains after stopping the containers.

To run the applications from Maven instead, start PostgreSQL and the pricing service first:

```bash
export POSTGRES_PASSWORD='your-local-password'
docker compose up -d postgres
mvn -f pricing-eligibility-api/pom.xml spring-boot:run
```

In another terminal, start the order service:

```bash
export POSTGRES_PASSWORD='your-local-password'
SPRING_DATASOURCE_PASSWORD="$POSTGRES_PASSWORD" \
  PRICING_BASE_URL=http://localhost:8081 \
  mvn -f delivery-order-api/pom.xml spring-boot:run
```

## Local database connection

The database is PostgreSQL 16, started by Docker Compose. The order service connects with these local settings:

| Setting | Value |
|---|---|
| Host | `localhost` (from your machine); `postgres` (from another Compose service) |
| Port | `5432` |
| Database | `delivery` |
| Username | `delivery` |
| Password | `POSTGRES_PASSWORD` environment variable |
| JDBC URL | `jdbc:postgresql://localhost:5432/delivery` |

The pricing service does not connect to a database.

## OpenAPI and Swagger

The pricing service contract is maintained in [`docs/openapi/pricing-eligibility-api.yaml`](docs/openapi/pricing-eligibility-api.yaml). Maven uses this OpenAPI 3.0 specification to generate the Spring API interface and models. The controller implements that interface, and the API tests validate responses against the contract.

For the running pricing service:

- Swagger UI: <http://localhost:8081/swagger-ui.html>
- OpenAPI JSON: <http://localhost:8081/v3/api-docs>
- Source YAML: [`docs/openapi/pricing-eligibility-api.yaml`](docs/openapi/pricing-eligibility-api.yaml)

For the order service, Swagger UI is at <http://localhost:8080/swagger-ui.html>.

The pricing endpoint is `POST /api/v1/pricing/evaluations`. A valid request includes a UUID `requestId`, Dutch origin and destination postal codes, a positive integer `weightInGrams`, and a `deliveryType` of `STANDARD`, `NEXT_DAY`, or `SAME_DAY`. An eligible evaluation returns an itemized price in EUR. Business ineligibility is returned as HTTP `200` with `eligible: false` and a `rejectionCode`; invalid requests return HTTP `400` problem details.

## Tests and coverage

Run the pricing service tests and its JaCoCo coverage check:

```bash
mvn -f pricing-eligibility-api/pom.xml clean verify
```

Run both services' test suites:

```bash
mvn -f pricing-eligibility-api/pom.xml test
mvn -f delivery-order-api/pom.xml test
```

Pricing tests cover API/OpenAPI contract behavior, request validation, correlation IDs, tariff configuration, price calculation, weight-band boundaries, maximum weight, same-day route eligibility, postal-code normalization, and urban-area surcharge boundaries and application. The pricing build enforces at least **90% line coverage**; the order service build enforces at least **85%**. JaCoCo reports are generated under each module's `target/site/jacoco/` directory after `verify`.

The Postman collection for positive and negative pricing scenarios is [`pricing-eligibility-api/postman/pricing-eligibility-api.postman_collection.json`](pricing-eligibility-api/postman/pricing-eligibility-api.postman_collection.json). Set its `baseUrl` variable if the service is not running on the default port.

## Pricing rules

Pricing rules are small Spring-managed components with separate responsibilities:

- `EligibilityRule` implementations reject an evaluation (for example, `WeightLimitRule` or `SameDayRouteRule`). Eligibility rules run in `@Order` sequence and stop at the first rejection.
- `PriceComponentRule` implementations optionally return a named `Money` component (for example, `BasePriceRule`, `WeightSurchargeRule`, or `UrbanAreaSurchargeRule`). The service collects and sums these components into the response.
- Tariff values such as maximum weight, base prices, weight bands, and urban areas are configured under `tariff` in `pricing-eligibility-api/src/main/resources/application.yml`. Urban surcharge is applied once per route, even when both postal codes match a configured area.

To add an eligibility rule, implement `EligibilityRule`, return `Optional.empty()` when the input passes, and return a `Rejection` with a stable code and message otherwise. Register it as a Spring `@Component` and assign an `@Order` so its position relative to other eligibility checks is explicit. To add a price component, implement `PriceComponentRule`, return an optional typed component using `Money`, and register/order it as a component. If its type changes the public response, update the OpenAPI `PriceComponent` schema as well. Add unit or policy tests for pass/fail behavior, ordering where relevant, and boundary cases.

## Architectural decisions

- **Separate responsibilities:** order persistence and pricing eligibility/calculation are distinct services. The order service owns order data; the pricing service can evaluate requests without database state.
- **Contract-first API:** the OpenAPI YAML is the pricing API source of truth; generated types reduce drift between the documented contract and controller signatures.
- **Composable policy rules:** eligibility checks and price components are independent Spring components, making rules testable and extensible without putting pricing logic in the controller.
- **Configuration-driven tariffs:** tariff changes do not require changes to rule code. Startup validation checks that tariff values and bands are internally consistent.
- **Exact monetary arithmetic:** prices use `BigDecimal` through the `Money` value object rather than floating-point arithmetic.
- **Explicit API outcomes:** business rejections are valid evaluation results; malformed or invalid input is represented separately with HTTP `400` problem details.
