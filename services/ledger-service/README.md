# ledger-service

The financial source of truth (ADR-004): an immutable double-entry journal and the balances of record.
It records postings; it does not know why money moved (that is transfer intent) or whether an account is blocked.
Independent build: own `pom.xml`, own database, Dockerfile and CI (ADR-001, ADR-007).

## Invariants, and where each is enforced

| Invariant | Code | Database |
|---|---|---|
| Debits = credits per posting, one currency, at least 2 legs | `PostingRules` | deferred constraint trigger `check_posting_balanced` (judged at commit) |
| Postings and entries never change | no update path exists | triggers refuse UPDATE, DELETE and TRUNCATE |
| One `postingKey` = at most one posting | replay or `409 POSTING_KEY_REUSED` | `uq_postings_key` |
| A posting is reversed at most once | `409 POSTING_ALREADY_REVERSED` | `uq_postings_reverses` |
| CUSTOMER balances never go below zero | checked under the row lock | `ck_customer_not_negative` |
| Cached balance = sum of entries | updated in the posting transaction | `InvariantMonitor` re-checks every 60s, gauge `banking.ledger.invariant.violations` |

Tests try to break each database rule directly with SQL, bypassing the app.

## Run

```
mvn verify      # 15 tests; integration tests use Testcontainers Postgres 17 and Kafka 3.9
mvn -B package -DskipTests && docker build -t ledger-service .
```

Environment: `LEDGER_DB_URL`, `LEDGER_DB_USER`, `LEDGER_DB_PASSWORD`, `KAFKA_BOOTSTRAP_SERVERS`, `OAUTH_ISSUER_URI`.

## API

| Method and path | Scope | Notes |
|---|---|---|
| `PUT /api/v1/accounts/{id}` | `ledger:admin` | open a ledger account `{kind: CUSTOMER or INTERNAL, currency}`; 201 new, 200 same, 409 different |
| `GET /api/v1/accounts/{id}/balance` | `ledger:read` | `balanceMinor` (credits minus debits) and `asOfPostingSequence` |
| `POST /api/v1/postings` | `ledger:post` | `{postingKey, currency, valueDate?, legs[{accountId, side, amountMinor, currency}]}`; 201 new, 200 replay |
| `GET /api/v1/postings/{id}` | `ledger:read` or `ledger:post` | |
| `GET /api/v1/postings?postingKey=` | `ledger:read` or `ledger:post` | how transfer-service resolves `POSTING_UNKNOWN` |
| `POST /api/v1/postings/{id}/reversals` | `ledger:admin` | `{reversalKey, reasonCode}`; swaps every leg |

Amounts are integers in minor units (ADR-006). Scope checks run before body validation, so a caller without the scope
learns nothing about the request format.

## Error codes

POSTING_NOT_FOUND 404, POSTING_UNBALANCED 422, POSTING_INVALID 422, POSTING_KEY_REUSED 409, POSTING_ALREADY_REVERSED 409,
LEDGER_ACCOUNT_NOT_FOUND 422, LEDGER_ACCOUNT_CONFLICT 409, LEDGER_CURRENCY_MISMATCH 422, INSUFFICIENT_FUNDS 422,
LEDGER_INVARIANT_VIOLATION 500 (the database caught what the code missed: page someone), REQUEST_INVALID 400,
UNAUTHENTICATED 401, ACCESS_DENIED 403, INTERNAL_ERROR 500.

## Concurrency

A posting locks its accounts with `SELECT ... FOR UPDATE ORDER BY account_id`, so two postings over the same accounts
can't deadlock, and then takes the next `posting_sequence`. The sequence is therefore increasing per account in commit
order. Globally it is unique and increasing but can have gaps (a rolled-back posting burns a number); consumers must
not treat a gap as a lost posting. A rejected posting (for example insufficient funds) leaves nothing behind, so its
key can be used again.

Tested: 40 parallel 700-minor debits against a 10,000 balance give exactly 14 successes, no overdraft, and the
invariant monitor reports zero violations; 10 parallel requests with one key give one posting and nine replays.

## Events

Topic `banking.ledger.events.v1`. `PostingRecorded` for every posting (reversals included, so consumers always see
the legs), plus `PostingReversed` for a reversal. Partition key is the original posting id, so a posting and its
reversal stay in order. Delivered through the outbox, at-least-once; dedupe on `eventId`.

## Known failure modes

| Failure | What happens | Signal |
|---|---|---|
| Hot account (many debits at once) | postings queue on the row lock; latency rises, nothing breaks | `http.server.requests` p99 on `/postings`, Postgres lock waits |
| Caller times out but the posting committed | caller retries with the same key and gets a replay | `banking.ledger.postings{outcome=replayed}` |
| Kafka down | postings succeed; events wait in the outbox | `banking.outbox.pending`, `banking.outbox.oldest.age` |
| Bug writes an unbalanced posting | database refuses the commit, `LEDGER_INVARIANT_VIOLATION` | error log + 500s |
| Someone edits balances by hand | `InvariantMonitor` reports drift | `banking.ledger.invariant.violations{invariant=balance_matches_entries}` > 0 |
