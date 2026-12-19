# Platform context and service boundaries

Status: Phase A (design). Source: Prompt 00, refined by Prompts 01-15.

## Scope

A core-banking platform for current and savings accounts, internal transfers, outbound payments through a sandbox provider, and the evidence needed to investigate incidents. No real money, no real customer data.

Out of scope: party/customer management, KYC/AML, cards, lending, statements, interest. `partyId` is an opaque external reference everywhere (Prompt 01 §3).

## Catalogue

| Service | Prompt | Owns | Does NOT own | Sync APIs it serves | Events it publishes | Consumes |
|---|---|---|---|---|---|---|
| account-service | 01 | Account lifecycle, status, metadata, optional ledger-derived balance projection | Party data, balances of record, transfers | `POST/GET /api/v1/accounts`, `GET .../status`, block/unblock/close actions | `AccountCreated`, `AccountActivated`, `AccountBlocked`, `AccountUnblocked`, `AccountClosed` | `PostingRecorded` (only for the balance projection) |
| ledger-service | 02 | Immutable double-entry journal, postings, balances of record | Why money moved (transfer intent), account status | `POST /api/v1/postings` (idempotent), `GET /api/v1/accounts/{id}/balance`, `GET /api/v1/postings/{id}` | `PostingRecorded`, `PostingReversed` | none |
| transfer-service | 03 | Transfer lifecycle and orchestration, transfer idempotency | Balances, account state, risk policy | `POST /api/v1/transfers`, `GET /api/v1/transfers/{id}` | `TransferRequested`, `TransferCompleted`, `TransferFailed`, `TransferReversed` | none (calls account, fraud-risk, ledger, beneficiary synchronously) |
| reconciliation-service | 04 | Findings: inconsistencies between transfer, ledger and event-processing state | Any financial state; never repairs | `GET /api/v1/findings`, finding lifecycle actions | `FindingRaised`, `FindingResolved` | transfer, ledger and payment events |
| beneficiary-service | 05 | Saved payees: lifecycle, validation, activation/blocking | Party data, account data | `POST/GET /api/v1/beneficiaries`, activate/block | `BeneficiaryAdded`, `BeneficiaryActivated`, `BeneficiaryBlocked` | `AccountClosed` (block payees of closed accounts) |
| fraud-risk-service | 06 | Deterministic risk decisions with reason codes and policy version | Money movement | `POST /api/v1/risk-decisions` (idempotent) | `RiskDecisionMade` | `TransferCompleted` (velocity counters) |
| payment-service | 07 | Outbound payment lifecycle behind a `PaymentProvider` port (sandbox only) | Ledger entries (requests them), transfers | `POST /api/v1/payments`, `GET .../{id}`, refund | `PaymentInitiated`, `PaymentCaptured`, `PaymentFailed`, `PaymentRefunded` | provider callbacks (webhook, signed) |
| notification-service | 08 | Delivery of email/SMS/push, templates, preferences, delivery audit | Any financial truth | `GET /api/v1/notifications/{id}` (ops only) | `NotificationDelivered`, `NotificationFailed` | account, transfer, payment events |
| api-gateway | 09 | Routing, JWT edge validation, coarse authz, rate limits, correlation id | Business rules, fine-grained authz | All public routes | none | none |
| banking-event-contracts | 10 | Versioned JSON Schemas, envelope, compatibility rules and tests | Domain models | n/a | n/a | n/a |
| observability | 11 | OTel Collector, Prometheus, Grafana, Loki, Tempo, alert rules | Business data | n/a | n/a | telemetry |
| infrastructure | 12 | Compose, Kubernetes, Helm, environment overlays, CI/CD patterns | Service code | n/a | n/a | n/a |
| integration-tests | 13 | End-to-end flows through public APIs/events only | Service internals | n/a | n/a | n/a |
| chaos-lab | 14 | Fault injection, incident scenarios, sealed ground truth | Business code | n/a | n/a | n/a |
| rca-agent | 15 | Read-only investigation, evidence, hypotheses, RCA reports, evaluation | Any write to the platform | `POST /api/v1/investigations` | `InvestigationCompleted` | alerts |

## Core flow: internal transfer

```
client ─▶ api-gateway ─▶ transfer-service  POST /transfers  (Idempotency-Key)
                             │ 1. persist transfer REQUESTED + outbox TransferRequested (one tx)
                             │ 2. GET account-service /accounts/{debit}/status, /{credit}/status
                             │ 3. POST fraud-risk-service /risk-decisions      → APPROVE | REVIEW | REJECT
                             │ 4. POST ledger-service /postings (postingKey = transferId)
                             │ 5. persist COMPLETED + outbox TransferCompleted (one tx)
                             ▼
                  outbox relay ─▶ Kafka banking.transfer.events.v1
                                      ├─▶ notification-service (inbox, dedupe by eventId)
                                      ├─▶ reconciliation-service (matches transfer ↔ ledger)
                                      └─▶ fraud-risk-service (velocity counters)
```

Transfer states: `REQUESTED → VALIDATED → RISK_APPROVED → POSTED → COMPLETED`, with `REJECTED` (validation or risk), `IN_REVIEW` (risk REVIEW), `FAILED` (terminal, nothing posted) and `POSTING_UNKNOWN` (ledger call timed out; resolved by an idempotent retry or a ledger lookup, never by guessing). Full state machine in the transfer-service design.

The ledger is the financial source of truth (Prompt 01 §2). Every other service's view of money is derived and must say how it is rebuilt.

## Invariants the platform guarantees

1. For every posting, the sum of debits equals the sum of credits per currency (ledger, enforced in SQL and code).
2. Postings are immutable; corrections are new reversing postings.
3. One `postingKey` produces at most one posting (unique constraint + idempotent API).
4. A transfer reaches `COMPLETED` only after the ledger confirms its posting.
5. A state change and its outbox event commit in the same local transaction in every service.
6. Every consumer deduplicates by `eventId` (inbox table) before side effects.
7. A `CLOSED` account never returns to `ACTIVE`; a `BLOCKED` or `CLOSED` debit account cannot start a transfer.
8. No service reads another service's database. Integration is via versioned APIs and events only.
9. Notifications and reconciliation never change financial state.
