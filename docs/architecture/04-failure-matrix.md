# Failure and recovery matrix (platform level)

Service-specific matrices extend this in each service's design doc.

| Failure | Detection | Behaviour | Recovery | Money at risk? |
|---|---|---|---|---|
| Ledger times out during a transfer posting | Client timeout, `TRANSFER_POSTING_UNKNOWN` log, `banking_transfers_total{outcome="posting_unknown"}` | Transfer → `POSTING_UNKNOWN`; client gets 202 with status link | Scheduled resolver queries `GET /postings?postingKey=` then completes or retries with the same key | No: idempotent `postingKey` |
| Ledger rejects (insufficient funds, closed account) | 4xx with `LEDGER_*` code | Transfer → `FAILED` with reason | None needed | No |
| Account service down | Circuit breaker open, `TRANSFER_DEPENDENCY_UNAVAILABLE` | New transfers rejected fast with 503 | Automatic when breaker closes | No |
| Fraud-risk down | Breaker open | Fail closed: transfer → `IN_REVIEW` (Prompt 06 "safe degradation"), never auto-approve | Ops review queue | No |
| Kafka unavailable | Outbox age and pending count rising | Business writes continue; events wait in outbox | Relay drains when Kafka returns | No |
| Outbox relay stuck | `banking_outbox_oldest_age_seconds` alert | Downstream (notifications, recon) stale | Restart relay; rows are retried | No (but recon may raise stale findings) |
| Consumer redelivery / rebalance | Rebalance count, `banking_inbox_duplicates_total` | Inbox drops duplicates | None | No |
| Poison event | DLQ count > 0 | Moved to DLQ after 5 attempts; partition continues | Fix, replay from DLQ | No |
| DB connection pool exhausted | `hikaricp_connections_pending > 0`, `*_DB_TIMEOUT` | Requests fail with 503 | Find the slow query or held transaction | No (writes are atomic) |
| Duplicate client request | Idempotency table hit | Stored response replayed | None | No |
| Concurrent debits on one account | Row lock / optimistic version in ledger | Serialised; second sees new balance | None | No |
| Clock skew between hosts | Trace vs log timestamps disagree | Ordering decisions use DB time or aggregate versions, never host time | Fix NTP | No |
| Provider (payments) double callback | Webhook dedupe by provider event id | Second callback ignored | None | No |
