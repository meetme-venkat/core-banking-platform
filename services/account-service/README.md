# account-service

Owns accounts and their lifecycle. It does not hold balances (the ledger does) and it never moves money.
Independent build: own `pom.xml`, own database, own Dockerfile and CI (ADR-001, ADR-007).

```
PENDING_ACTIVATION --activate--> ACTIVE --block--> BLOCKED --unblock--> ACTIVE
ACTIVE | BLOCKED --close--> CLOSED (terminal)
```

Only `ACTIVE` allows debits (`/status` returns `debitsAllowed`). Transfer-service checks it before posting.

## Run

```
mvn verify                 # 223 tests; integration tests start Postgres 17 and Kafka 3.9 with Testcontainers
mvn -B package -DskipTests && docker build -t account-service .
```

Configuration comes from environment variables only: `ACCOUNT_DB_URL`, `ACCOUNT_DB_USER`, `ACCOUNT_DB_PASSWORD`,
`KAFKA_BOOTSTRAP_SERVERS`, `OAUTH_ISSUER_URI`, `TRACE_SAMPLING`. No secrets live in files.

## API

See [docs/openapi.yaml](docs/openapi.yaml). Every write needs `Idempotency-Key`. Same key and same body replays the
stored response with `Idempotent-Replayed: true`; same key and a different body is `409 IDEMPOTENCY_KEY_REUSED`.

| Scope | Allows |
|---|---|
| `accounts:write` | open an account for the caller's own `party_id` claim |
| `accounts:read` | read own accounts (others get 404, so existence is not revealed) |
| `accounts:read-status` | `/status` only, for services; no party data |
| `accounts:manage` | activate, block, unblock, close |
| `accounts:admin` | everything |

## Error codes

| errorCode | HTTP | Meaning |
|---|---|---|
| ACCOUNT_NOT_FOUND | 404 | no such account, or not yours |
| ACCOUNT_STATE_TRANSITION_INVALID | 409 | e.g. activate a blocked account (use unblock) |
| ACCOUNT_CURRENCY_UNSUPPORTED | 422 | currency not in `account.supported-currencies` |
| ACCOUNT_PARTY_MISMATCH | 403 | opening an account for another party |
| ACCOUNT_NUMBER_COLLISION | 503 | no free number after 5 tries; retry with the same key |
| ACCOUNT_CONCURRENT_MODIFICATION | 409 | optimistic lock lost; re-read and retry |
| IDEMPOTENCY_KEY_MISSING / _INVALID | 400 | header absent or not `[A-Za-z0-9._:-]{1,64}` |
| IDEMPOTENCY_KEY_REUSED | 409 | key already used for a different request |
| IDEMPOTENCY_REQUEST_IN_PROGRESS | 409 | the first request with this key is still running |
| REQUEST_INVALID | 400 | body or parameters fail validation |
| UNAUTHENTICATED / ACCESS_DENIED | 401 / 403 | token missing or scope missing |
| INTERNAL_ERROR | 500 | logged with the correlationId; no internals in the response |

## Events

Topic `banking.account.events.v1`, key = accountId, contracts in `contracts/schemas/account`. Published through the
transactional outbox (ADR-003): the state change, audit row and outbox row commit together, and a relay publishes with
`acks=all` and idempotence on. Delivery is at-least-once; consumers dedupe on `eventId`.

## Evidence for RCA

Logs are JSON with `correlationId`, `requestId`, `operation`, `errorCode`, `traceId`, `spanId`. Metrics:
`banking.account.lifecycle{action,outcome}`, `banking.outbox.pending`, `banking.outbox.oldest.age`, plus HTTP and
JVM metrics on `/actuator/prometheus`. The audit table is append-only at the database (rules refuse UPDATE/DELETE).

## Known failure modes

| Failure | What happens | Signal |
|---|---|---|
| Kafka down | API keeps working; events wait in the outbox, then publish in order | `banking.outbox.pending` and `oldest.age` rise, `OUTBOX_PUBLISH_FAILED` warnings |
| Send timed out but broker got it | the relay resends; consumers see a duplicate with the same `eventId` | duplicate offsets with one eventId (tested) |
| Postgres down | writes fail with 500, nothing half-done | 5xx rate, Hikari timeouts |
| Concurrent retries with one key | one account is created; others replay or get 409 in progress | tested with 8 parallel requests |
| Two operators change one account | one wins, the other gets 409 | `ACCOUNT_CONCURRENT_MODIFICATION` |

The full account number is shown once, in the create response. Logs, events and reads carry only the masked form;
a test scans the captured log output for the full number. The idempotency table stores the create response so it
can be replayed, which means it holds the full number: restrict access to it and purge old rows.
