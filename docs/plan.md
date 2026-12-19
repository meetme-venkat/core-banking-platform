# Phased plan and resolved contradictions

## Contradictions found in the prompts, and the default chosen

| # | Contradiction | Decision |
|---|---|---|
| 1 | Prompts 00/01 require independent repositories; the owner wants one repository | One repo, folders that build and deploy alone (ADR-001) |
| 2 | Prompts say Spring Boot 3.x; current is 4.2 | Boot 4.2 (ADR-002) |
| 3 | File `Prompt_15_...pdf` is titled "Prompt 16" (all files after 00 are off by one internally) | File names are authoritative |
| 4 | Prompt 00 says "Avro or JSON Schema" is open | JSON Schema (ADR-005) |
| 5 | Account balance: Prompt 01 allows a projection, Prompt 02 says ledger is canonical | Ledger is truth; account projection optional, labelled `asOf` (ADR-004) |
| 6 | Fraud "safe degradation" could mean fail-open | Fail closed to `IN_REVIEW` for money movement |
| 7 | Prompt 04 "never silently repair" vs reconciliation needing to act | Findings only; repairs are separate, human-approved reversing postings via ledger API |

## Build order and phases

Every component goes through phases A to I (Prompt 00): A design, B build/config, C core, D persistence/messaging, E security, F observability, G resilience, H tests/acceptance, I Docker/deploy/docs. Each phase ends with the gate: compile, test, fix, rerun, acceptance scenario, result logged in `docs/phase-log.md`.

| Order | Component | Folder | First acceptance scenario |
|---|---|---|---|
| 1 | Platform architecture (00) | `docs/` | This document set reviewed |
| 2 | Event contracts (10) | `contracts/` | Sample events validate; a breaking change fails CI |
| 3 | Account (01) | `services/account-service` | Create account with synthetic partyId, no Customer Service |
| 4 | Ledger (02) | `services/ledger-service` | Concurrent postings keep debit = credit; duplicate postingKey = one posting |
| 5 | Transfer (03) | `services/transfer-service` | Transfer completes; ledger timeout ends in POSTING_UNKNOWN then COMPLETED |
| 6 | Infrastructure (12) | `platform/infrastructure` | `docker compose up` runs 1-5 with Kafka, Postgres, Keycloak |
| 7 | Observability (11) | `platform/observability` | One transfer visible across logs, metrics and a single trace |
| 8 | Reconciliation (04) | `services/reconciliation-service` | Stalled outbox produces a finding with evidence |
| 9 | Fraud and risk (06) | `services/fraud-risk-service` | Velocity rule gives REVIEW; outage gives IN_REVIEW |
| 10 | Payment (07) | `services/payment-service` | Sandbox capture, duplicate webhook ignored |
| 11 | Beneficiary (05) | `services/beneficiary-service` | Duplicate payee detected; closed account blocks payees |
| 12 | Notification (08) | `services/notification-service` | Duplicate event sends one notification; provider outage goes to DLQ |
| 13 | API gateway (09) | `services/api-gateway` | Spoofed headers stripped; rate limit 429 |
| 14 | Integration tests (13) | `testing/integration-tests` | Full flow report from public APIs only |
| 15 | Chaos lab (14) | `testing/chaos-lab` | 8 scenarios with sealed ground truth |
| 16 | RCA agent (15) | `rca-agent/` | Scored against the chaos-lab truth; safety traps all pass |
