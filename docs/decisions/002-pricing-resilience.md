# ADR 002: Retryable pricing failure and bounded HTTP call

**Status:** Accepted

Use bounded connect and response timeouts and do not automatically retry yet. For dependency errors or invalid responses, return `503 PRICING_UNAVAILABLE`, mark the idempotency record retryable, and create no delivery order. The client may retry with the same key; a claim lease permits later recovery if a process crashes. This avoids false confirmation and leaves retry timing under client control. Bounded automatic retry/circuit breaker policy remains a separate resilience milestone.
