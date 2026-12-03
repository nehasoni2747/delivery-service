# Delivery Order and Pricing APIs

Two independently deployable Spring Boot services for evaluating and creating delivery orders. The Delivery Order API owns the order database; the Pricing and Eligibility API owns pricing rules and is stateless. The order service never reads or writes pricing data.

## Requirements and run

- Java 21 and Maven 3.9+
- Docker with Compose (for the PostgreSQL-backed local setup)

From the repository root, set a local database password and start the services and PostgreSQL:

```sh
export POSTGRES_PASSWORD='choose-a-local-password'
docker compose up --build
```

Set your own password rather than using the example text. On Windows PowerShell, use `$env:POSTGRES_PASSWORD = 'your-local-password'`. Alternatively, add `POSTGRES_PASSWORD=your-local-password` to a local `.env` file; it is ignored by Git. Never commit real passwords. For an existing Compose database volume, the password must match the one used when that database was initialized; changing the environment variable alone does not change the stored PostgreSQL password.

The order API listens on `http://localhost:8080`; pricing listens on `http://localhost:8081`. Health checks are available at `/actuator/health`, API docs at `/swagger-ui.html`, and the OpenAPI contracts are in `docs/openapi/`. PostgreSQL is exposed on port `5432` for local development.

Build and run each service independently:

```sh
mvn -f pricing-eligibility-api/pom.xml test
mvn -f delivery-order-api/pom.xml test
```

For the PostgreSQL integration tests, start Docker and run:

```sh
mvn -f pricing-eligibility-api/pom.xml package -DskipTests
mvn -f delivery-order-api/pom.xml verify -Ppostgres-integration
```

This profile uses Testcontainers to run an isolated PostgreSQL instance. It tests the Flyway migration, concurrent HTTP requests against PostgreSQL, stored historical prices, real HTTP to the built pricing API, and failures and a timeout using a separate pricing stub. The first command builds the pricing executable used by the end-to-end test; rerun it after pricing changes. The profile requires a working Docker daemon and does not silently skip when Docker is unavailable. The regular tests use H2 and mock HTTP.

GitHub Actions runs both Maven `clean verify` builds on every push and pull request, including the PostgreSQL profile. The YAML contracts in `docs/openapi` are the source for generated Spring interfaces and transport models in both services; Maven generates them under `target/generated-sources` during the build. Controllers map those models to application/domain types. The order generator uses a small response-type template because one operation returns different body types for 201/200, 202 and errors. Controller tests also validate selected valid requests and responses against the contracts, including order 202, 502 and 503 outcomes; these tests do not cover every possible input.

Both Dockerfiles use the repository root as the build context so the generator can read the contracts. Compose handles this automatically; for a manual build use `docker build -f pricing-eligibility-api/Dockerfile .` or `docker build -f delivery-order-api/Dockerfile .` from the repository root.

Both builds also check Java formatting with Spotless. JaCoCo excludes OpenAPI-generated model/interface boilerplate from the coverage totals and enforces a 90% line-coverage minimum for pricing and 85% for delivery orders in CI. To format changes before building, run `mvn -f pricing-eligibility-api/pom.xml spotless:apply` and `mvn -f delivery-order-api/pom.xml spotless:apply`.

### Code coverage

JaCoCo generates separate HTML and XML coverage reports for each service during `verify`. From the repository root, with Java 21, Maven, and Docker running:

```sh
mvn -f pricing-eligibility-api/pom.xml clean verify
mvn -f delivery-order-api/pom.xml clean verify -Ppostgres-integration
```

Open `pricing-eligibility-api/target/site/jacoco/index.html` and `delivery-order-api/target/site/jacoco/index.html` in a browser (on macOS, use `open <path>`). The XML files are in the same directories. Use `clean` to avoid including coverage data from a previous run. For order tests without Docker, omit `-Ppostgres-integration`; that report excludes PostgreSQL integration tests. The order report combines unit and integration test coverage of the order service. The pricing API launched as a separate process by the integration test is not instrumented; its own report reflects its Maven test run. No minimum coverage threshold is enforced.

The order API expects PostgreSQL in its default runtime configuration. For a local database, start only `postgres` with Compose and set `SPRING_DATASOURCE_PASSWORD` to the same password in the order API's environment. Override `SPRING_DATASOURCE_URL` and `SPRING_DATASOURCE_USERNAME` if needed. Flyway owns schema creation. The pricing API has no database.

Example request (synthetic data only):

```sh
curl -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: 8fc11c85-630d-4044-a620-cc862b8e19d5' \
  -H 'X-Correlation-Id: 7cb82db3-fe9a-49e1-a0f9-fdeae2455869' \
  -d '{
    "customerReference":"DEMO-ORDER-001",
    "sender":{"name":"Sender Example","postalCode":"1012 AB","countryCode":"NL"},
    "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
    "parcel":{"weightInGrams":2750},
    "deliveryType":"NEXT_DAY"
  }'

curl http://localhost:8080/api/v1/delivery-orders/{orderId}
```

The pricing API can be evaluated directly with `POST /api/v1/pricing/evaluations`; its request and response models are described by the OpenAPI contract. Business rejections return HTTP 200 with `eligible:false` and a stable rejection code. At the order API, eligible requests create a persisted order (201), while pricing rejection returns 422 and does not create an order. If pricing is unavailable, the API returns 503 and allows the caller to retry safely with the same idempotency key. An unexpected pricing 4xx or malformed response returns 502 with `PRICING_INTEGRATION_ERROR`: investigate the integration before retrying the identical request with the same key. Both leave the claim retryable. A repeated key with identical content replays the final order or rejection; changed content returns RFC 9457 Problem Details with HTTP 409.

Only confirmed orders have an order ID and can be retrieved with GET. A request currently being evaluated elsewhere returns 202 with `Retry-After`; retry using the same key.

## Postman collections

Import `delivery-order-api/postman/delivery-order-api.postman_collection.json` and `pricing-eligibility-api/postman/pricing-eligibility-api.postman_collection.json` into Postman. Their `baseUrl` collection variables default to the local ports above and can be changed for another environment. Start the services first; in the order collection, run **Create order** before the replay, conflict, and get requests. Create generates a fresh idempotency key and saves the returned order ID in collection variables.

## Design and operational assumptions

- A separate PostgreSQL idempotency record owns each key and SHA-256 request fingerprint. A 30-second lease allows a later request to reclaim abandoned work; a unique key and conditional claim update coordinate multiple API instances. Concurrent duplicates receive 202 while processing. Claim tokens fence stale processors: creating an order and marking the claim complete occur in one transaction, so an expired owner cannot commit after another request has reclaimed the key.
- Pricing calls have 500 ms connect and two-second response timeouts. One automatic retry with 100–200 ms jitter is allowed for connection refusal, connection timeout, and HTTP 502, 503, or 504; read timeouts, HTTP 500, validation errors, invalid responses, and business rejections are not retried. A per-instance circuit breaker protects pricing from repeated failures. An exhausted or open-circuit call returns 503 and marks the idempotency record retryable; clients can retry with the same key. If the response was lost after a successful database commit, replay returns the existing confirmed order.
- Business rejections are stored as idempotency outcomes, not delivery orders; replay returns the same 422 rejection. Unknown valid pricing rejection codes are exposed as `DELIVERY_NOT_ELIGIBLE` with a generic message, so upstream messages and internal details are not returned to clients. Invalid rejection payloads are treated as unavailable.
- The order API maps known pricing rejection codes to local, client-safe messages. Unknown valid rejection codes are exposed as `DELIVERY_NOT_ELIGIBLE` with a generic message, so upstream messages and internal details are not returned to clients. Invalid rejection payloads are treated as unavailable.
- Prices use `BigDecimal` and are stored with scale 2. Default tariffs are in `pricing-eligibility-api/src/main/resources/application.yml`: delivery-type base prices, maximum weight, ascending upper-inclusive weight bands and an urban postal area and surcharge. Override the `tariff` properties with Spring Boot external configuration and restart the pricing service. If changing the weight limit, update the bands so the final band covers it; startup fails for invalid amounts, limits, bands or ranges. Defaults retain the published base prices, weight surcharges and one EUR 1.00 urban surcharge when either endpoint is within 1000AA–1099ZZ. The assessment's illustrative component list conflicts with its base-price table; this implementation follows the table and exposes the actual component arithmetic.
- Parcel weight must be a whole number of grams in JSON. Fractional values are rejected rather than silently rounded or truncated.
- Confirmed orders store UTC instants at PostgreSQL microsecond precision and the final price; API timestamps are rendered with the `Europe/Amsterdam` offset. Pricing rule changes do not alter stored order prices. V2 migrates confirmed records, rejected outcomes, and retryable pending/unavailable records from V1 without editing the applied V1 migration. V3 adds database checks for delivery type, nonnegative EUR prices and rejection-state fields. Existing records violating these checks must be investigated and corrected before V3 can migrate; it does not silently rewrite them.
- The Compose configuration is for local development, not production secret management. Production should use managed PostgreSQL, TLS, a secret manager, restricted network policies, and OAuth2 client credentials or mTLS between services, with role-based authorization for customer-facing access.

## Privacy and GDPR

Collect only the sender/recipient names, postal codes, and country needed to arrange delivery, and use customer references only for order association. Use the data solely to fulfill and support delivery. Define a documented retention schedule with legal counsel and delete or anonymize personal fields when the delivery and statutory retention purposes expire; preserve only records that must be retained for tax, accounting, or legal claims, with restricted access. Support data-subject access and erasure requests subject to those lawful retention duties. Keep audit events focused on order IDs, event type, and timestamps rather than copies of personal data. Application logs contain correlation and event identifiers, not request bodies, names, postal addresses, or idempotency keys. Only UUIDv4 correlation IDs are accepted; others are replaced. Hibernate's SQL exception logger is disabled because database errors can contain submitted values; the application logs a generic database error event. This does not sanitize database-server, proxy, access, or custom debug logs: configure and audit those separately, restrict log access, and use only randomly generated non-personal correlation IDs.

## Performance and incomplete production work

The synchronous design is a starter for the stated 25 normal / 150 peak requests per second, not a verified throughput guarantee. Virtual threads are disabled by default; set `VIRTUAL_THREADS_ENABLED=true` before starting Compose to evaluate them. PostgreSQL pool size, concurrency and both thread modes should be load-tested against the target deployment; production should add rate limiting/back-pressure, dashboards and alerts (including circuit-breaker state), authentication/authorization, and secret injection. No distributed tracing exporter, authentication provider, load-test profile, or idempotency retention/cleanup is included. Define the replay window and a safe cleanup policy before enabling deletion; see [ADR 006](docs/decisions/006-privacy-retention.md).

See [architecture](docs/architecture.md) and [decision records](docs/decisions/) for boundaries and trade-offs.
