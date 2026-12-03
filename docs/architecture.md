# Architecture

```mermaid
flowchart LR
  Client -->|REST/JSON, idempotency key| OrderAPI[Delivery Order API]
  OrderAPI -->|JPA, Flyway| Orders[(PostgreSQL: confirmed orders)]
  OrderAPI -->|JDBC, atomic claim and lease| Idempotency[(PostgreSQL: idempotency records)]
  OrderAPI -->|REST/JSON, timeout, retry, circuit breaker| PricingAPI[Pricing and Eligibility API]
```

The Pricing API is stateless and owns the pricing/eligibility rules. The Order API validates the request and atomically claims its idempotency key in its own database, then calls pricing without an open database transaction. Confirmed orders and idempotency records have separate lifecycles: only eligible deliveries are stored in `delivery_orders`; rejected outcomes and retryable processing state live in `idempotency_records`. Each application has its own build and Docker image.

## Request outcomes

`POST /api/v1/delivery-orders` returns 201 for a newly confirmed order and 200 when replaying an existing confirmed order. A business rejection returns 422 and is replayed from the idempotency record; it does not create an order. Pricing transport/server failures return 503; unexpected pricing 4xx and malformed responses return 502 `PRICING_INTEGRATION_ERROR`. Both leave the key retryable, but integration errors should be investigated before retrying. A matching request arriving while another owner holds a live claim receives 202 with `Retry-After`. Reusing a key with different normalized content returns 409. Only confirmed orders have IDs; unknown order IDs are 404. Request and constraint failures use RFC 9457 Problem Details.

The Pricing API returns HTTP 200 for both eligible and ineligible evaluations, with `eligible` and an optional rejection code distinguishing the business outcome. Invalid input is 400. This avoids treating routine eligibility decisions as server failures.

## Reliability and scaling

The idempotency record's primary key resolves cross-instance claim races. A 30-second lease makes abandoned `IN_PROGRESS` claims reclaimable. Every owner receives a claim token, and conditional state updates require that token. Creating an order and setting the idempotency record to `COMPLETED` share one transaction, so a stale owner cannot create an orphaned order or overwrite a newer owner's outcome. Rejections are persisted separately; exhausted transport errors or invalid responses set `RETRYABLE_FAILURE`. No database transaction is held during pricing HTTP I/O.

### Request sequence

```mermaid
sequenceDiagram
  participant C as Client
  participant O as Order API
  participant DB as PostgreSQL
  participant P as Pricing API
  C->>O: POST with Idempotency-Key
  O->>DB: Atomically claim key and fingerprint
  DB-->>O: Owner token, replay, conflict, or in-progress
  O->>P: Evaluate (bounded timeout, optional retry)
  P-->>O: Price, business rejection, or failure
  O->>DB: Finalize with owner token
  Note over O,DB: Confirmed order and completion commit together
  O-->>C: 201, 200, 202, 409, 422, or 503
```

Only a newly acquired claim calls pricing. A duplicate with the same fingerprint receives 202 while processing or the stored result after completion; a different fingerprint receives 409. If an expired claim is reclaimed, the old token cannot finalize it, even if its pricing call completes later.

### Pricing resilience

Each evaluation uses a 500 ms connect timeout and a two-second response timeout per attempt. Resilience4j retries **once**, with 100–200 ms jitter, only for connection refusal, connection timeout and HTTP 502, 503 or 504. Both attempts use the same pricing request ID. HTTP 500, read timeouts, 4xx responses, malformed responses and normal business rejections are not retried. Exhausted transport/server failures return 503 and leave the idempotency record retryable.

The circuit breaker is per Order API instance and wraps the retry, so each logical evaluation counts once. After at least 10 calls, it opens at 50% failure in a 20-call window. Open calls fail fast without contacting pricing; after 10 seconds, up to three half-open trial calls determine recovery. Normal business rejections count as successes; 4xx responses do not affect the breaker. The breaker is not shared across instances or persisted across restarts.

Retry and circuit transitions are structured events without request bodies or personal data. Correlation IDs are propagated; distributed trace/span IDs and an external tracing exporter are not implemented. `/actuator/health`, `/actuator/info`, and `/actuator/metrics` are available, but these breaker events are logs, not exposed breaker metrics.

The lease is recovery for abandoned claims, not a background worker: a later request with the same key performs reclamation after expiry. If clients never retry, stale records remain `IN_PROGRESS` until then and no delivery order is created.

### Capacity assumptions

The assessment assumes 25 order requests per second normally, 150 at peak, pricing latency of 50–150 ms normally and 2–5 seconds when degraded, and multiple Order API instances.

- **Database:** Each Order API instance defaults to a maximum of 20 Hikari connections, configurable through `DB_POOL_SIZE`, and waits at most two seconds for a connection. Short claim/finalization transactions do not hold connections during pricing calls. The combined pool sizes across all instances must fit PostgreSQL's available connections.
- **Timeouts:** Pricing has a 500 ms connection timeout and a two-second response timeout per attempt, with at most one retry for selected failures. These are not a hard end-to-end deadline. A degraded pricing request that exceeds the read timeout returns `PRICING_UNAVAILABLE`.
- **Threads and back-pressure:** The synchronous HTTP call occupies a request thread while it waits. Platform threads remain the default. Set `VIRTUAL_THREADS_ENABLED=true` to try Java 21 virtual threads; compare both modes under normal and degraded latency before deciding on deployment. Virtual threads do not increase database or downstream capacity, and timeouts and a circuit breaker do not replace admission control. No explicit rate limiter or bounded admission queue is configured.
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
