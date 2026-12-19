# transfer-service

Owns the transfer lifecycle and orchestrates one internal transfer: account checks, risk decision, one ledger
posting with both legs (ADR-004). It holds no balances and never decides funds; the ledger does, under its own lock.
Independent build: own `pom.xml`, database, Dockerfile and CI (ADR-001, ADR-007).

## States

```
REQUESTED -> VALIDATED -> RISK_APPROVED -> POSTED -> COMPLETED
    |            |              |   \
    |            |              |    -> POSTING_UNKNOWN -> POSTED -> COMPLETED (or REJECTED by the ledger)
    |            |              -> REJECTED (ledger refused, e.g. insufficient funds)
    |            -> IN_REVIEW (risk REVIEW) | REJECTED (risk REJECT) | FAILED (risk unavailable)
    -> REJECTED (account checks) | FAILED (account-service unavailable)
```

Money can only move from RISK_APPROVED on. Every state before it fails safely (`posted=false`); every state after it
is settled by asking the ledger again with the same `postingKey = transferId`, never by guessing. Every transition is
a compare-and-set on the row plus a line in the append-only `transfer_state_log`, in the same transaction as its
outbox event.

## Run

```
mvn verify      # 11 tests; Testcontainers Postgres 17 + Kafka 3.9; account, risk, ledger and OAuth are faked over HTTP
mvn -B package -DskipTests && docker build -t transfer-service .
```

Environment: `TRANSFER_DB_URL/USER/PASSWORD`, `KAFKA_BOOTSTRAP_SERVERS`, `OAUTH_ISSUER_URI`, `OAUTH_TOKEN_URI`,
`TRANSFER_CLIENT_ID`, `TRANSFER_CLIENT_SECRET`, `ACCOUNT_SERVICE_URL`, `RISK_SERVICE_URL`, `LEDGER_SERVICE_URL`.

## API

`POST /api/v1/transfers` (scope `transfers:write`, `Idempotency-Key` required)
`{debitAccountId, creditAccountId, amountMinor, currency, reference?}`. Responses: `201` with the final state
(COMPLETED, REJECTED, FAILED), `202` when the outcome is still open (IN_REVIEW, POSTING_UNKNOWN; poll the GET).
Same key and body: `200` with the transfer's current state and `Idempotent-Replayed: true`. Same key, other body:
`409 IDEMPOTENCY_KEY_REUSED`. Same key while the first call is still running: `409 IDEMPOTENCY_REQUEST_IN_PROGRESS`.

`GET /api/v1/transfers/{id}`: the initiating party (`transfers:read`) or operations (`transfers:read-all`); anyone
else gets 404.

## How it calls other services

| Call | Auth | On failure |
|---|---|---|
| account-service `GET /accounts/{debit}` | the customer's own token, so account-service enforces ownership | REJECTED (404 = not yours) or FAILED (down) |
| account-service `GET /accounts/{credit}/status` | service token (`accounts:read-status`) | REJECTED or FAILED |
| fraud-risk-service `POST /risk-decisions`, `decisionKey = transferId` | service token | fails closed: FAILED `TRANSFER_RISK_UNAVAILABLE` |
| ledger-service `POST /postings`, `postingKey = transferId` | service token | 4xx: REJECTED; timeout, reset, 5xx, 401/403/429, open circuit: POSTING_UNKNOWN |

Service tokens come from OAuth2 client credentials and are cached. Timeouts are 1 s connect and 3 s read; each
dependency has its own circuit breaker (`resilience4j_circuitbreaker_*` metrics). The correlation id is forwarded.

## Recovery

`TransferRecovery` runs every 2 s. POSTING_UNKNOWN is re-posted with the same key after 5 s, backing off per attempt
up to 12x (at most a minute between tries), 200 transfers per run, so a backlog drains within about a minute of the
ledger coming back (found by the chaos lab: with 20 per run and 60x backoff, 5.7k transfers were still open 2 minutes
after a ledger latency fault cleared). RISK_APPROVED older than 60 s (the process died during the ledger call) is treated the same way.
REQUESTED or VALIDATED older than 60 s never reached the ledger and is failed with `TRANSFER_INTERRUPTED`.
Rows are picked with `FOR UPDATE SKIP LOCKED`; two replicas racing on one transfer is harmless because the ledger
replays the key and the state change is a compare-and-set.

Tested: ledger commits then times out, the transfer ends COMPLETED with one posting; ledger returns 500 for a while,
the transfer stays POSTING_UNKNOWN until the ledger answers; crashed RISK_APPROVED and VALIDATED rows are settled.

## Error codes

TRANSFER_NOT_FOUND 404, TRANSFER_SAME_ACCOUNT 400, TRANSFER_AMOUNT_INVALID 400, IDEMPOTENCY_KEY_MISSING / INVALID 400,
IDEMPOTENCY_KEY_REUSED / REQUEST_IN_PROGRESS 409, REQUEST_INVALID 400, UNAUTHENTICATED 401, ACCESS_DENIED 403.
Failure codes on REJECTED/FAILED transfers (and in `TransferFailed.failureCode`): TRANSFER_DEBIT_ACCOUNT_NOT_FOUND,
TRANSFER_CREDIT_ACCOUNT_NOT_FOUND, TRANSFER_DEBIT_ACCOUNT_NOT_ACTIVE, TRANSFER_CREDIT_ACCOUNT_NOT_ACTIVE,
TRANSFER_CURRENCY_MISMATCH, TRANSFER_RISK_REJECTED, TRANSFER_INSUFFICIENT_FUNDS, TRANSFER_POSTING_REJECTED,
TRANSFER_DEPENDENCY_UNAVAILABLE, TRANSFER_RISK_UNAVAILABLE, TRANSFER_INTERRUPTED.

## Evidence for RCA

Metrics: `banking.transfer.outcomes{outcome}`, `banking.transfer.failures{failureCode}`,
`banking.transfer.posting_unknown` and `.oldest.age`, circuit breaker state per dependency, outbox pending/age,
HTTP client timings. Logs carry `correlationId`, `transferId`, `errorCode`, trace and span ids. The state log answers
"what happened to transfer X, in what order, and who did it".

## Not built yet

IN_REVIEW has no follow-up flow (approve/decline by an analyst belongs with fraud-risk operations). `TransferReversed`
is in the contracts, but reversal will be exposed through an operations endpoint after reconciliation exists.
