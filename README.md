# Core Banking Platform

A production-style core-banking platform built from a set of 16 design prompts: accounts, a double-entry ledger, transfers, reconciliation, beneficiaries, fraud and risk, payments, notifications and an API gateway, plus event contracts, observability, infrastructure, end-to-end tests, a chaos lab and an RCA agent that investigates incidents on top of it all.

Synthetic data only. No real money, no real customers.

## Status

| Component | Folder | Status |
|---|---|---|
| Platform architecture (Prompt 00) | [`docs/`](docs/) | Phase A done |
| Event contracts (10) | [`contracts/`](contracts/) | Done: 23 events, 8 topics, 119 tests |
| Account service (01) | `services/account-service/` | Done: 223 tests on real Postgres and Kafka |
| Ledger service (02) | `services/ledger-service/` | Done: invariants enforced in code and database, 15 tests |
| Transfer service (03) | `services/transfer-service/` | Done: POSTING_UNKNOWN settled by idempotent re-post, 11 tests |
| Infrastructure (12), Observability (11) | [`platform/`](platform/) | Done: compose stack + Keycloak + OTel/Prometheus/Loki/Tempo/Grafana, smoke test passes |
| Reconciliation (04), Fraud & risk (06), Payment (07), Beneficiary (05), Notification (08), API gateway (09) | `services/` | Planned |
| Integration tests (13), Chaos lab (14) | `testing/` | Planned |
| RCA agent (15) | `rca-agent/` | Planned |

## Read first

1. [Platform context and service boundaries](docs/architecture/00-platform-context.md)
2. [Integration standards](docs/architecture/01-integration-standards.md): APIs, events, idempotency, errors
3. [Security](docs/architecture/02-security.md)
4. [Observability and RCA evidence](docs/architecture/03-observability-and-rca-evidence.md)
5. [Failure matrix](docs/architecture/04-failure-matrix.md)
6. [Testing strategy](docs/architecture/05-testing-strategy.md)
7. [Repository structure](docs/architecture/06-repository-structure.md)
8. [Plan and resolved contradictions](docs/plan.md)
9. [ADRs](docs/adr/)

## Ground rules

- Every folder builds alone (`mvn verify` with Docker running). No parent POM, no shared code, no cross-service database access (ADR-001, ADR-007).
- Java 21, Spring Boot 4.2, PostgreSQL + Liquibase, Kafka, OAuth2 (ADR-002).
- The ledger is the financial source of truth (ADR-004). Money is integer minor units (ADR-006).
- Outbox and inbox everywhere; at-least-once delivery made safe by dedupe (ADR-003).
