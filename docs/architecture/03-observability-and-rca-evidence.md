# Observability and the RCA evidence model

The platform is built to be investigated. Every incident should be explainable from telemetry alone, without production DB access or PII.

## Logs

JSON, one event per line, fields always present:

`timestamp, level, service, environment, version, correlationId, causationId, traceId, spanId, operation, errorCode, message`

plus domain ids where relevant (`accountId`, `transferId`, `postingId`, `eventId`). Never PII or secrets. `errorCode` is the same code returned in the problem response.

## Metrics (Micrometer → Prometheus)

- RED per endpoint: `http_server_requests_seconds` (Spring default), tagged by `uri` template, never by id.
- Domain counters: `banking_transfers_total{outcome}`, `banking_postings_total{result}`, `banking_risk_decisions_total{decision,policy_version}`.
- Outbox: `banking_outbox_pending`, `banking_outbox_oldest_age_seconds`, `banking_outbox_publish_failures_total`.
- Inbox/consumers: `banking_inbox_duplicates_total`, Kafka consumer lag, rebalances, DLQ count.
- JVM, Hikari (`hikaricp_connections_active/pending`), Postgres exporter.
- No high-cardinality labels: no account, transfer or user ids in tags.

## Traces

OpenTelemetry Java agent or Spring Boot OTel starter. Spans across HTTP, JDBC and Kafka (producer and consumer link via `traceparent` in the envelope).

## RCA evidence model

Things an investigator (human or the Prompt 15 agent) must be able to answer, and where the answer lives:

| Question | Evidence |
|---|---|
| What changed? | Deploy events with version and commit (CI annotations in Grafana), config change log, feature flags |
| When did it start, for whom? | Metrics with exemplars, logs filtered by `errorCode` |
| Which requests? | `correlationId` across logs, traces and events |
| Is money consistent? | Ledger balance queries, reconciliation findings |
| Is the pipeline flowing? | Outbox age, consumer lag, DLQ counts, rebalance counts |
| Was it the dependency? | Client-side latency and error metrics per downstream, circuit breaker state |

Each service README has a "Known failure modes" section: symptom, metric or log signature, likely cause, safe mitigation. The RCA agent reads these as its playbook.
