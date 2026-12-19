# account-service design notes

Layout is hexagonal: `domain` (Account, AccountNumber, AccountStatus, ErrorCode, no Spring), `application`
(AccountService use cases, ports, Idempotency), `adapter/in/web` (controller, problem handler, correlation filter),
`adapter/out/persistence` (JPA for accounts, JDBC for idempotency, audit and outbox), `adapter/out/messaging`
(OutboxRelay), `config`.

Decisions:
- One local transaction per use case: idempotency claim, state change, audit row, outbox row. Any failure rolls all
  of it back, including the idempotency claim, so a retry with the same key runs again.
- Idempotency claim is `INSERT ... ON CONFLICT DO NOTHING` on (client|endpoint, key). A concurrent duplicate blocks on
  the row until the first commits, then replays. Fingerprint = SHA-256 of endpoint + request JSON.
- `activate` works only from PENDING_ACTIVATION. A blocked account returns to ACTIVE only via `unblock`, so the audit
  trail always says why.
- Account numbers: 12 digits, prefix 40, Luhn check digit, generated with SecureRandom, unique constraint as the
  final guard. Collisions retry 5 times, then 503.
- The relay locks rows with `FOR UPDATE SKIP LOCKED` so several replicas can run, waits for the broker ack per event,
  and stops the batch on the first failure to keep per-account order.
- Non-owners get 404, not 403, so account ids can't be probed.
- Liquibase analytics is switched off: a bank service must not call out to third parties at startup.
