# banking-event-contracts (Prompt 10)

Versioned wire contracts for every event on the platform, the standard envelope, PII rules and the compatibility checks that stop a breaking change from merging.

No domain or JPA models live here (Prompt 10). Services copy the schema files they produce or consume and validate against them in their own tests.

## Layout

| Path | What |
|---|---|
| `schemas/envelope/EventEnvelope.v1.json` | Envelope every event uses (eventId, correlationId, causationId, aggregate version, traceparent) |
| `schemas/<domain>/<EventType>.v<N>.json` | Payload schemas, one file per event type and version (23 events, 8 topics) |
| `catalog.json` | Event → version → topic → producer → partition key → schema |
| `baseline/` | Released schemas. CI compares `schemas/` against it, so released contracts can only change compatibly |
| `examples/valid/` | One valid event per type |
| `examples/invalid/` | Events that must be rejected, each with the reason and the expected error |
| `COMPATIBILITY.md` | Evolution rules and the release process |

## Run

```bash
mvn verify      # 119 tests, no Docker needed
```

What the tests prove:

- Every schema is valid JSON Schema 2020-12, closed (`additionalProperties: false`), and named after its event and version.
- `catalog.json` and the schema files match exactly; topic names follow `banking.<domain>.<kind>.v<N>`; each event carries its partition key.
- Every valid example passes; every invalid example fails for its stated reason (float money, missing correlationId, unmasked account number, extra PII field, single-leg posting, a failed transfer marked as posted, unknown decision, lowercase currency).
- Semantic rules beyond JSON Schema: a `PostingRecorded` must balance (debits = credits) in one currency.
- PII governance: every property is classified (`x-pii`: none, reference, masked), personal-data field names are rejected, account numbers only as `maskedAccountNumber` with a mask-only pattern.
- Compatibility: no released schema is deleted or changed incompatibly in place. The checker itself is tested against each kind of breaking change.

## Topics

| Topic | Producer | Events |
|---|---|---|
| `banking.account.events.v1` | account-service | AccountCreated, AccountActivated, AccountBlocked, AccountUnblocked, AccountClosed |
| `banking.ledger.events.v1` | ledger-service | PostingRecorded, PostingReversed |
| `banking.transfer.events.v1` | transfer-service | TransferRequested, TransferCompleted, TransferFailed, TransferReversed |
| `banking.risk.decisions.v1` | fraud-risk-service | RiskDecisionMade |
| `banking.payment.events.v1` | payment-service | PaymentInitiated, PaymentCaptured, PaymentFailed, PaymentRefunded |
| `banking.beneficiary.events.v1` | beneficiary-service | BeneficiaryAdded, BeneficiaryActivated, BeneficiaryBlocked |
| `banking.reconciliation.findings.v1` | reconciliation-service | FindingRaised, FindingResolved |
| `banking.notification.events.v1` | notification-service | NotificationDelivered, NotificationFailed |
