# platform: infrastructure (Prompt 12) and observability (Prompt 11)

One command starts the core slice with real identity, messaging, storage and telemetry:

```
cp platform/compose/.env.example platform/compose/.env    # then set every value
platform/scripts/stack.sh up                              # builds the 3 service jars, starts everything, waits for health
platform/scripts/smoke.sh                                 # two synthetic customers, one transfer, telemetry checks
platform/scripts/stack.sh down                            # stop and delete data
```

| Component | Image | Port on host | Role |
|---|---|---|---|
| account-service, ledger-service, transfer-service | built from `services/*` | 8081, 8082, 8083 | the core slice |
| Postgres 17 | `postgres:17-alpine` | none | one database and one login per service (ADR-007) |
| Kafka 3.9 (KRaft) | `apache/kafka:3.9.1` | none | topics created up front with 6 partitions; auto-create off |
| Keycloak 26 | `keycloak/keycloak:26.4` | 8180 | realm `core-banking`: scopes, service clients, two synthetic customers |
| risk-stub | `wiremock/wiremock` | none | dev stand-in until fraud-risk-service exists (see `risk-stub/README.md`) |
| OpenTelemetry Collector | `otel/opentelemetry-collector-contrib` | none | traces (OTLP) to Tempo; container JSON logs to Loki |
| Prometheus 3 | `prom/prometheus` | 9090 | scrapes `/actuator/prometheus`, evaluates `alerts.yml` |
| Loki 3, Tempo 2.9, Grafana 12 | `grafana/*` | 3100, 3200, 3000 | logs, traces, dashboards; logs and traces linked by traceId |

## Identity

Keycloak issues every token as `http://keycloak:8080/realms/core-banking`, and the services validate issuer and
audience. `mobile-app` (password grant, demo only) gives customers `accounts:write accounts:read transfers:write
transfers:read` and a `party_id` claim equal to their Keycloak user id. `transfer-service` (client credentials) gets
`accounts:read-status ledger:post risk:assess`. `ops-console` (client credentials) gets the admin and manage scopes.
Client secrets and the demo password come from `.env` through Keycloak's placeholder substitution; the realm file
holds no secrets.

## Telemetry

- Traces: each service exports OTLP to the collector, then to Tempo. A transfer is one trace across transfer, account
  and ledger services (checked by hand on the first run: three services in the trace).
- Logs: services log JSON to stdout with `service`, `correlationId`, `traceId`, `spanId`, `errorCode`. The collector
  tails Docker's log files, keeps only lines that carry `service`, and sends them to Loki with `service_name`.
  Trade-off: this needs the Docker log directory mounted (`/var/lib/docker/containers`); on Kubernetes the same
  collector config reads `/var/log/pods` instead.
- Metrics and alerts: `observability/prometheus/alerts.yml`. Each alert names the evidence to look at first; they are
  the entry points for the RCA agent. Dashboard: Grafana > Core banking > "money flow health".

## Verified

`smoke.sh` on a clean stack: transfer COMPLETED, payer 97,500 and payee 2,500 minor units, Prometheus has the
transfer counters, Tempo has the traces, Loki has the transfer's log lines, all 7 alert rules load healthy.
The first run found a real bug: Keycloak 26 leaves `sub` out of tokens unless the `basic` scope is assigned, which
made account-service write an audit row with no actor (500). Fixed in the realm, and the services now fall back to
`client:<azp>` so an audit row always has an actor.

## Gaps (known, planned)

- Ledger accounts are opened by an operations call (`PUT /ledger/accounts/{id}`); provisioning them from
  `AccountActivated` needs a ledger consumer with an inbox.
- Kubernetes manifests and Helm charts are next; this compose file is for local runs, demos and the chaos lab.
