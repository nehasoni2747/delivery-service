# Architecture

```mermaid
flowchart LR
  Client -->|REST/JSON, idempotency key| OrderAPI[Delivery Order API]
  OrderAPI -->|JPA, Flyway| Orders[(PostgreSQL: delivery orders)]
  OrderAPI -->|REST/JSON, bounded timeout| PricingAPI[Pricing and Eligibility API]
```

The Pricing API is stateless and owns the pricing/eligibility rules. The Order API validates the order, atomically claims its idempotency key in its own database, then calls pricing without an open database transaction. It persists the final price and outcome on the order record. HTTP business rejections are normal evaluation responses; transport errors and malformed responses result in `PRICING_UNAVAILABLE`. Each application has its own build and Docker image.

## Request outcomes

`POST /api/v1/delivery-orders` returns 201 for the first persisted result and 200 for a replay of the same key and payload. The order status can be `PRICING_PENDING`, `CONFIRMED`, `REJECTED`, or `PRICING_UNAVAILABLE`. A pending duplicate receives the existing pending representation rather than starting a second pricing evaluation. Reusing the key with a different normalized request is 409. Unknown order IDs are 404. Request and constraint failures use RFC 9457 Problem Details.

The Pricing API returns HTTP 200 for both eligible and ineligible evaluations, with `eligible` and an optional rejection code distinguishing the business outcome. Invalid input is 400. This avoids treating routine eligibility decisions as server failures.

## Reliability and scaling

An order row with a unique idempotency key is committed before the pricing HTTP call. PostgreSQL's unique constraint resolves cross-instance races. The losing insert reads and returns the winning row, checking the content fingerprint first. Network calls are outside transactions, with a 500 ms connect timeout, a two-second response timeout, and no retry; retrying could amplify a degraded dependency and is unnecessary for deterministic evaluations. An unavailable or malformed response is explicit and never confirms an order. A recovery worker for long-lived pending orders is a production follow-up.

### Capacity assumptions

The assessment assumes 25 order requests per second normally, 150 at peak, pricing latency of 50–150 ms normally and 2–5 seconds when degraded, and multiple Order API instances.

- **Database:** Each Order API instance defaults to a maximum of 20 Hikari connections, configurable through `DB_POOL_SIZE`, and waits at most two seconds for a connection. Transactions do not hold connections during pricing calls. The combined pool sizes across all instances must fit PostgreSQL's available connections.
- **Timeouts:** Pricing has a 500 ms connection timeout and a two-second response timeout, with no retries. A degraded pricing request that exceeds the response timeout is marked `PRICING_UNAVAILABLE`.
- **Threads and back-pressure:** The synchronous HTTP call occupies a servlet request thread while it waits. The application uses the server's default thread limits; timeouts bound waits, but there is no explicit rate limiter or bounded admission queue configured. Set and load-test limits for the deployment rather than treating timeouts as complete back-pressure.
- **Horizontal scaling:** The Order API is stateless apart from PostgreSQL. Multiple instances can share the database, whose unique constraint enforces idempotency across instances. Pricing is stateless.

These are design assumptions, not measured throughput guarantees. Load-test normal and peak traffic, including degraded pricing and database contention, before claiming the target capacity. Health, info, and metrics actuator endpoints are exposed. A correlation ID is accepted or generated and propagated to the pricing call.

### Worked examples

**Whole-gram validation.** Weight is an integer number of grams in the JSON contract. With the services running locally, this Order API request sends a fractional weight:

```sh
curl -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: fractional-weight-example' \
  -d '{
    "customerReference":"DEMO-WEIGHT-EXAMPLE",
    "sender":{"name":"Sender Example","postalCode":"1012 AB","countryCode":"NL"},
    "recipient":{"name":"Recipient Example","postalCode":"5611EM","countryCode":"NL"},
    "parcel":{"weightInGrams":20000.9},
    "deliveryType":"STANDARD"
  }'
```

Expected result: HTTP 400. The fractional value is rejected rather than rounded down to 20,000:

```http
HTTP/1.1 400
Content-Type: application/problem+json

{
  "type": "about:blank",
  "title": "Invalid request",
  "status": 400,
  "detail": "The request is missing required data or contains invalid JSON.",
  "instance": "/api/v1/delivery-orders"
}
```

For a valid whole-gram value, change `20000.9` to `20000`; it passes weight parsing and validation. It may still receive a pricing business rejection if a separate pricing rule rejects the order.

**Pool sizing across replicas.** The default pool allows up to 20 database connections per Order API instance. Four instances could therefore use up to 80 connections. PostgreSQL also needs capacity for migrations, administration, monitoring, and other clients, so the pool size and replica count must be chosen together. For example, with a PostgreSQL limit of 100 and 20 connections reserved for other use, a pool of 20 permits at most four Order API instances at that limit. This is a connection-budget example, not a recommended replica count.

**Effect of slow pricing.** Little's Law gives a rough estimate of requests waiting on pricing: concurrent requests ≈ arrival rate × response time. At 25 requests/second and 100 ms latency, about 2.5 requests are waiting on average; at 150 requests/second and a 2-second response time, about 300 are waiting. The configured 2-second timeout bounds an individual wait but does not cap the number of waiting requests. Load tests should therefore include slow and unavailable pricing, and deployment-level concurrency limits or admission control should be considered before production.
