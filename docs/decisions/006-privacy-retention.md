# ADR 006: Data privacy and retention

**Status:** Accepted principles; retention and deletion are not yet implemented

## Context

Confirmed orders contain names, postal codes and customer references. Idempotency records contain keys, fingerprints and outcomes. Retaining them indefinitely increases privacy and operational risk.

## Alternatives

Indefinite retention preserves replay and historical orders but accumulates data. A fixed automated purge without an agreed policy could violate legal obligations or allow a late retry to create a duplicate order.

## Decision

Collect only data needed for delivery and avoid request bodies and personal fields in application logs. Define retention periods and deletion or anonymization procedures with the data owner and legal counsel before production; restrict access and protect backups. No duration or automatic cleanup is currently implemented. A future idempotency expiration policy must publish the replay window and coordinate deletion with active leases and order retention.

## Consequences

Until cleanup exists, records persist indefinitely. Operators must not assume erasure, backup expiry or legal compliance is automated. Expiring a key ends its replay guarantee and can permit a new order if a client later reuses it; privacy and idempotency policies must be designed together.
