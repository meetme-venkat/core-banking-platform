# Testing strategy

| Level | Where | Tools | Must prove |
|---|---|---|---|
| Domain unit | each service | JUnit 5, AssertJ | Invariants, state machines, money arithmetic, error codes |
| Persistence | each service | Testcontainers PostgreSQL, Liquibase | Schema, constraints (unique keys, debit=credit check), optimistic locking |
| Idempotency and concurrency | each service | Testcontainers, `ExecutorService` races | Same key twice = one effect; concurrent debits never overdraw |
| Messaging | each service | Testcontainers Kafka (KRaft) | Outbox atomicity (rollback = no event), inbox dedupe, DLQ |
| Contract | services + banking-event-contracts | JSON Schema validation, Pact for HTTP | Producers emit valid events; consumers accept them; providers honour consumer expectations |
| Security | each service | Spring Security test, MockMvc | 401/403 paths, scope checks, ownership, no PII in logs (log scan test) |
| Failure | each service | WireMock faults, Toxiproxy | Timeouts give `*_UNKNOWN` not `FAILED`; breakers; retries bounded |
| End-to-end | banking-integration-tests | Compose or Testcontainers with real images | account → transfer → ledger → outbox → Kafka → reconciliation, duplicates, recovery, traceability |
| Chaos | banking-chaos-lab | Toxiproxy, pod kill, load | Scenarios with sealed ground truth for the RCA agent |

Phase gate (Prompt 00): at the end of every phase, compile, run tests, fix, rerun, run the phase's acceptance scenario, and record the verified result in the service's `docs/phase-log.md`. No phase starts on a known failure.

`mvn verify` in a service folder needs only Docker. No other service has to run.
