# Delivery Order API

A Spring Boot service that creates and retrieves delivery orders. It calls the [Pricing and Eligibility API](../pricing-eligibility-api/README.md), then persists confirmed orders and their price breakdown in PostgreSQL.

## Run locally

Prerequisites: Java 21, Maven, and Docker Compose for PostgreSQL. From the repository root, start the database and pricing service:

```bash
export POSTGRES_PASSWORD='your-local-password'
docker compose up -d --build postgres pricing-eligibility-api
```

Then start the order service from this directory, using the same password:

```bash
export SPRING_DATASOURCE_PASSWORD='your-local-password'
mvn spring-boot:run
```

The order service defaults to port `8080` and calls pricing at `http://localhost:8081`. Override these with `SERVER_PORT` and `PRICING_BASE_URL`. Health: <http://localhost:8080/actuator/health>. Alternatively, run the full stack as described in the [repository README](../README.md).

## Local database connection

The local Compose database uses PostgreSQL 16:

| Setting | Value |
|---|---|
| Host / port | `localhost:5432` from the host; `postgres:5432` from Compose |
| Database | `delivery` |
| Username | `delivery` |
| Password | The `POSTGRES_PASSWORD` value used to start Compose |
| JDBC URL | `jdbc:postgresql://localhost:5432/delivery` |

Set `SPRING_DATASOURCE_PASSWORD` when running the application directly; `SPRING_DATASOURCE_URL` and `SPRING_DATASOURCE_USERNAME` can override the local defaults. Flyway applies migrations in [`src/main/resources/db/migration`](src/main/resources/db/migration), and Hibernate validates the schema on startup.

## OpenAPI and Swagger

The contract is [`../docs/openapi/delivery-order-api.yaml`](../docs/openapi/delivery-order-api.yaml). Maven generates the API interface and models from this OpenAPI specification.

- Swagger UI: <http://localhost:8080/swagger-ui.html>
- Runtime OpenAPI JSON: <http://localhost:8080/v3/api-docs>
- `POST /api/v1/delivery-orders`: create an order with a required `Idempotency-Key` header.
- `GET /api/v1/delivery-orders/{orderId}`: retrieve a confirmed order.

Create returns `201` for a new order, `200` for a completed replay, `202` for an in-progress request, `409` for a key reused with different content, and `422` for a pricing rejection. Invalid input returns `400`; pricing integration failures and unavailability return `502` and `503`, respectively. See the contract for response bodies and retry headers.

## Tests and coverage

From this directory:

```bash
mvn clean verify
```

Tests cover validation and API contracts, idempotency and request fingerprints, order persistence, pricing-client response handling, retries, and circuit breaking. JaCoCo enforces **85% minimum line coverage**, excluding generated code. The report is `target/site/jacoco/index.html`.

PostgreSQL and cross-service integration tests require Docker and a built pricing application JAR. From the repository root:

```bash
mvn -f pricing-eligibility-api/pom.xml package
mvn -f delivery-order-api/pom.xml verify -Ppostgres-integration
```

Import [`postman/delivery-order-api.postman_collection.json`](postman/delivery-order-api.postman_collection.json) for positive and negative API scenarios. The collection covers confirmed orders and idempotent replay, the supported delivery types, request validation, pricing rejections, and order retrieval errors. Its default `baseUrl` is `http://localhost:8080`; start PostgreSQL and both APIs first, then run the collection in order because replay, conflict, and retrieval scenarios use the order created by the first request. The `202`, `502`, and `503` outcomes require controlled concurrency or pricing-service fault injection and are documented in the collection rather than run as deterministic requests.

## Rules and integration

The order API validates request fields, including Dutch postal codes and `NL` country codes, and requires a valid idempotency key. Pricing eligibility and tariff rules are owned by the pricing service, not duplicated in the order service. The pricing client sends a normalized route, parcel weight, and delivery type, and checks the response before an order is confirmed.

To add a pricing or eligibility rule, follow the [pricing service rule extension guide](../pricing-eligibility-api/README.md#rules-and-extension). Review the order service's `PricingClient` mapping if the new rule introduces a rejection code: unrecognized codes are mapped to `DELIVERY_NOT_ELIGIBLE`. Update the API contracts, integration handling, and tests as needed when changing the response shape.

## Architectural decisions

- **Separate services:** order creation and persistence are independent of the stateless pricing policy.
- **Contract-first API:** generated interfaces and models derive from the OpenAPI contract, with API contract tests to detect drift.
- **Idempotent creation:** a persisted key and request fingerprint distinguish replays, in-progress requests, and conflicting requests.
- **Durable price snapshot:** confirmed orders store the evaluated price components so subsequent retrieval does not recalculate pricing.
- **Resilient dependency calls:** the pricing client validates responses and uses timeouts, retry, and a circuit breaker for supported transient failures.
- **Managed database schema:** Flyway migrations manage PostgreSQL schema changes; Hibernate validates rather than creates the schema.
