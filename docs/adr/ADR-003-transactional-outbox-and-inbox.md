# ADR-003: Transactional outbox for producers, inbox for consumers

Status: Accepted (2026-12-19)

## Decision
Every state change that other services must hear about writes an `outbox_events` row in the same local transaction. A relay inside the service polls (`FOR UPDATE SKIP LOCKED`, batch 100) and publishes with an idempotent producer. Every consumer writes an `inbox` row keyed by `eventId` in the same transaction as its side effect, and commits the Kafka offset afterwards.

## Why not alternatives
- Dual write (DB then Kafka): loses or invents events on crash.
- Debezium CDC: strong option, but adds a Connect cluster before the first service exists. Can replace the relay later without changing the table.
- Exactly-once Kafka transactions: don't cover the database side effect.

## Consequences
At-least-once delivery everywhere, made harmless by inbox dedupe. Outbox age and size become key RCA signals.
