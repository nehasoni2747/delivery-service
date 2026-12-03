# ADR 005: API errors and HTTP status codes

**Status:** Accepted for this assessment

## Context

Clients must distinguish a completed order, a business rejection, an in-flight duplicate and a temporary dependency failure without relying on internal exception messages.

## Alternatives

Returning 200 for every outcome simplifies transport handling but obscures failures. Returning the same server error for rejection and outage would prevent clients from deciding whether to retry.

## Decision

The order API returns 201 for creation, 200 for a confirmed replay, 202 with `Retry-After` for in-progress work, 409 for a changed request under an existing key, 422 for a business rejection, 502 `PRICING_INTEGRATION_ERROR` for an unexpected pricing 4xx or invalid response, and 503 with `Retry-After` and `PRICING_UNAVAILABLE` for pricing transport/server failures. Invalid input is 400 and a missing order is 404. Errors use Problem Details with safe messages; 202 uses a separate JSON status body. Retry the identical request with the same idempotency key after 202 or 503; investigate a 502 before retrying that same request and key. Pricing returns 200 with `eligible: false` for an evaluated rejection and 400 for invalid input.

## Consequences

Clients must handle distinct outcomes and preserve their key on retry. Internal failures are not exposed in response details; unexpected failures return a generic 500. These semantics are part of the versioned contracts and changes require coordinated client updates.
