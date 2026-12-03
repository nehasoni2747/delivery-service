# ADR 004: Service boundaries and database ownership

**Status:** Accepted for this assessment

## Context

Order creation needs pricing and eligibility decisions, while confirmed orders must retain their original price. The two services should be independently deployable.

## Alternatives

A shared database or a single service would simplify calls and transactions, but couple schemas and release cycles. Asynchronous messaging could decouple availability, at the cost of a more complex pending-order workflow.

## Decision

The order service owns PostgreSQL, including orders and idempotency records. The stateless pricing service owns its pricing rules and exposes an HTTP evaluation API; the order service does not access pricing storage. Confirmed orders retain the evaluated price. Only a confirmed order is persisted as an order.

## Consequences

Pricing can evolve independently, but synchronous order creation depends on its availability. Bounded retries, a circuit breaker and retryable idempotency outcomes mitigate failures, not eliminate them. There is no distributed transaction; changing boundaries or adding pricing persistence requires an explicit ownership and migration decision.
