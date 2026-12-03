# ADR 002: Bounded retries and circuit breaker for pricing

**Status:** Accepted

Use 500 ms connection and two-second response timeouts. Retry once with 100–200 ms jitter for connection refusal, connection timeout and HTTP 502, 503 or 504; do not retry read timeouts, HTTP 500, 4xx responses, invalid payloads or business rejections. Pricing is a stateless evaluation, and both attempts use the same pricing request ID.

A per-instance Resilience4j circuit breaker wraps the retry operation: a logical evaluation counts once. It opens at 50% failure after at least 10 calls in a 20-call window, remains open for 10 seconds, and permits three half-open trial calls. Business rejections count as successes and HTTP 4xx responses are ignored by the breaker. An open circuit or exhausted transport/server failure returns `503 PRICING_UNAVAILABLE`; invalid responses and unexpected pricing 4xx return `502 PRICING_INTEGRATION_ERROR`. Both mark the idempotency claim retryable and create no order; investigate integration errors before retrying the same key. A 30-second claim lease remains longer than the configured per-attempt timeouts and backoff, but is not a hard end-to-end deadline; token fencing protects against late completions.
