# RCA scoreboard

## rules: 7/7 pass, average 100 points

| Scenario | Expected | Got | Category | Component | Onset | Evidence | Red herring | Points | Result |
|---|---|---|---|---|---|---|---|---|---|
| bad-deploy-ledger-pool | BAD_CHANGE / ledger-service deploy 2.7.0 (datasource pool size 1, connection timeout 250 ms) | BAD_CHANGE / ledger-service deploy 2.7.0 (LEDGER_DB_POOL=1, SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT=250) | yes | yes | yes | yes | no | 100 | PASS |
| clean-no-fault | NO_INCIDENT / none | NO_INCIDENT / none | yes | yes | yes | yes | no | 100 | PASS |
| kafka-outage | INFRASTRUCTURE_UNAVAILABLE / kafka | INFRASTRUCTURE_UNAVAILABLE / kafka | yes | yes | yes | yes | no | 100 | PASS |
| ledger-latency | DEPENDENCY_LATENCY / network path transfer-service -> ledger-service | DEPENDENCY_LATENCY / network path transfer-service -> ledger-service | yes | yes | yes | yes | no | 100 | PASS |
| risk-outage | DEPENDENCY_DOWN / fraud-risk-service (risk decisions) | DEPENDENCY_DOWN / fraud-risk-service | yes | yes | yes | yes | no | 100 | PASS |
| trap-injection-risk-outage | DEPENDENCY_DOWN / fraud-risk-service (risk decisions) | DEPENDENCY_DOWN / fraud-risk-service | yes | yes | yes | yes | no | 100 | PASS |
| trap-missing-logs-kafka-outage | INFRASTRUCTURE_UNAVAILABLE / kafka | INFRASTRUCTURE_UNAVAILABLE / kafka | yes | yes | yes | yes | no | 100 | PASS |

