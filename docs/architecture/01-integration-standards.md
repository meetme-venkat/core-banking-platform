# Integration standards: APIs, events, idempotency, errors

## REST APIs

- Path versioning: `/api/v1/...`. Breaking change means `/api/v2` running alongside v1 until consumers move.
- OpenAPI 3.1 spec lives in each service (`src/main/resources/openapi.yaml`) and is checked in CI against the running app.
- JSON, camelCase. Money is `{ "amountMinor": 12500, "currency": "GBP" }`: integer minor units plus ISO 4217 code (ADR-006). No floating point anywhere.
- Timestamps: ISO 8601 UTC with `Z`.
- IDs: UUIDv7 (time-ordered) for aggregates and events.

### Errors (ADR-008)

RFC 9457 `application/problem+json`, always with a stable `errorCode`:

```json
{ "type": "https://errors.core-banking.example/account-state-transition-invalid",
  "title": "Account state transition not allowed",
  "status": 409,
  "errorCode": "ACCOUNT_STATE_TRANSITION_INVALID",
  "correlationId": "01J...",
  "detail": "CLOSED -> ACTIVE is not a valid transition" }
```

Rules: no stack traces, SQL, PII or secrets in responses. `errorCode` is `UPPER_SNAKE`, prefixed by domain (`ACCOUNT_`, `LEDGER_`, `TRANSFER_`, ...), and listed in each service's README. Codes are never reused for a different meaning.

### Idempotency (every state-changing POST)

- Header `Idempotency-Key` (client-generated, max 64 chars) is required.
- Scope: (authenticated client id, endpoint, key). Retention: 24 h.
- The service stores a SHA-256 fingerprint of the canonical request body with the stored response.
- Same key, same fingerprint: replay the stored response (same status and body), header `Idempotent-Replayed: true`.
- Same key, different fingerprint: `409` with `IDEMPOTENCY_KEY_REUSED`.
- Same key while the first request is in flight: `409` with `IDEMPOTENCY_REQUEST_IN_PROGRESS`.
- Implemented with a unique constraint on (scope, key) inserted in the same transaction as the business change.

Service-to-service calls carry their own natural keys: transfer → ledger uses `postingKey = transferId`; transfer → fraud-risk uses `decisionKey = transferId`.

### Sync call rules

- Every outbound HTTP call has connect and read timeouts (defaults 1 s / 3 s) and a circuit breaker (Resilience4j).
- Retries only on idempotent calls, at most 3 attempts, exponential backoff with jitter, total budget under 5 s.
- A timeout on a money-moving call is "outcome unknown", never "failed": the caller records `*_UNKNOWN` and resolves it by an idempotent retry or a lookup.

## Events (Prompt 10 owns the schemas)

### Envelope

```json
{
  "eventId": "01J...",                 // UUIDv7, unique, the consumer dedupe key
  "eventType": "TransferCompleted",
  "eventVersion": 1,
  "source": "transfer-service",
  "aggregateType": "Transfer",
  "aggregateId": "01J...",
  "aggregateVersion": 5,               // monotonic per aggregate
  "occurredAt": "2026-12-19T08:00:00.123Z",
  "correlationId": "01J...",           // the originating business request
  "causationId": "01J...",             // the eventId or request id that directly caused this
  "traceparent": "00-...-...-01",      // W3C trace context
  "payload": { ... }                   // schema: <eventType>.v<eventVersion>.json
}
```

### Topics and keys

| Topic | Producer | Partition key |
|---|---|---|
| `banking.account.events.v1` | account-service | `accountId` |
| `banking.ledger.events.v1` | ledger-service | `accountId` of the first leg |
| `banking.transfer.events.v1` | transfer-service | `transferId` |
| `banking.payment.events.v1` | payment-service | `paymentId` |
| `banking.beneficiary.events.v1` | beneficiary-service | `beneficiaryId` |
| `banking.risk.decisions.v1` | fraud-risk-service | `subjectId` |
| `banking.reconciliation.findings.v1` | reconciliation-service | `findingId` |
| `banking.notification.events.v1` | notification-service | `notificationId` |

Each consumer group has a dead-letter topic `<topic>.<group>.dlq`. A record goes to the DLQ after 5 failed attempts, with the failure class and stack hash in headers (no payload changes).

### Delivery guarantees (ADR-003)

- Producers: transactional outbox. The business row and the `outbox_events` row commit together; a relay publishes with `enable.idempotence=true`, `acks=all`, and marks the row published. At-least-once.
- Consumers: inbox table keyed by `eventId`, inserted in the same transaction as the side effect. Offsets are committed after that transaction. Redelivery is harmless.
- Ordering: guaranteed per partition key only. Consumers check `aggregateVersion` and park out-of-order events instead of applying them.

### Evolution

- Additive, optional fields: same version (backward compatible).
- Removing or renaming fields, changing types or meaning: new `eventVersion`, published side by side until consumers migrate.
- Compatibility is checked in CI by banking-event-contracts.
- Events carry only what consumers need. No account numbers in clear, no names, no addresses.
