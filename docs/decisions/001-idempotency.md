# ADR 001: Database-backed idempotency

**Status:** Accepted

Persist each idempotency key in a dedicated table under a primary-key constraint, with a SHA-256 fingerprint, lifecycle state, owner token, and expiring lease. Only a confirmed delivery is stored in `delivery_orders`; business rejections and retryable failures remain idempotency outcomes. A same-key/same-content retry replays a completed result, receives 202 while a live owner processes it, or reclaims retryable/expired work. A same-key/different-content request conflicts. Claim acquisition and finalization use conditional database operations, so correctness spans API instances without process-local locks. Order creation and claim completion are atomic in one transaction, and owner tokens fence stale work.
