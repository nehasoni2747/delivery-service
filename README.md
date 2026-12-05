# Delivery Order and Pricing APIs

Two Spring Boot services:
- **delivery-order-api** (port `8080`) — creates/replays delivery orders, persists data in PostgreSQL.
- **pricing-eligibility-api** (port `8081`) — checks eligibility and calculates price.

## 1) Run locally (both services + Swagger)

From repository root:

```bash
export POSTGRES_PASSWORD='your-local-password'
docker compose up --build
```

Services:

| Service | Port | Swagger UI | Health |
|---|---:|---|---|
| delivery-order-api | 8080 | http://localhost:8080/swagger-ui.html | http://localhost:8080/actuator/health |
| pricing-eligibility-api | 8081 | http://localhost:8081/swagger-ui.html | http://localhost:8081/actuator/health |
| PostgreSQL | 5432 | n/a | n/a |

If you want to run apps from Maven instead of Compose:

```bash
docker compose up -d postgres
mvn -f pricing-eligibility-api/pom.xml spring-boot:run
SPRING_DATASOURCE_PASSWORD="$POSTGRES_PASSWORD" mvn -f delivery-order-api/pom.xml spring-boot:run
```

## 2) Local database connection

`delivery-order-api` local defaults:

| Property | Value |
|---|---|
| Host | `localhost` |
| Port | `5432` |
| Database | `delivery` |
| Username | `delivery` |
| Password | `POSTGRES_PASSWORD` env value |
| JDBC URL | `jdbc:postgresql://localhost:5432/delivery` |

The pricing service is stateless and does not use a database.

## 3) Application properties for production

Local defaults stay in `application.yml`.
Production overrides are in:
- `delivery-order-api/src/main/resources/application-prod.yml`
- `pricing-eligibility-api/src/main/resources/application-prod.yml`

Use environment variables for secrets and endpoints, then run with:

```bash
SPRING_PROFILES_ACTIVE=prod
```

This keeps local settings simple and makes production changes isolated to profile/env configuration.

## 4) Urban postcode rule is now configurable

Urban surcharge uses a list under `tariff.urban-areas` (not a single hardcoded range):

```yaml
tariff:
  urban-areas:
    - { from: 1000, to: 1099, surcharge: 1.00 }
```

To add/remove urban rules, edit this list only (no controller change).
Pricing applies the urban surcharge once per route when origin or destination matches any configured area.

## 5) Rules integration (how services work together)

1. `delivery-order-api` validates request + idempotency key.
2. It calls `pricing-eligibility-api` (`POST /api/v1/pricing/evaluations`).
3. Pricing applies rules:
   - NL country only
   - Dutch postcode format
   - max weight / weight bands
   - same-day requires same 4-digit area
   - configurable urban-area surcharge
4. Eligible result => order and its immutable price-component breakdown are persisted; the breakdown is returned on create, idempotent replay, and order retrieval. Rejections/failures use documented API responses.

## 6) Code coverage (JaCoCo)

Run:

```bash
mvn -f pricing-eligibility-api/pom.xml clean verify
mvn -f delivery-order-api/pom.xml clean verify
```

Reports:
- `pricing-eligibility-api/target/site/jacoco/index.html`
- `delivery-order-api/target/site/jacoco/index.html`

Coverage gates in build:
- pricing-eligibility-api: **90% line coverage minimum**
- delivery-order-api: **85% line coverage minimum**
