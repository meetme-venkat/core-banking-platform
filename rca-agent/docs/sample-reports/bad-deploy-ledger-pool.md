# RCA: bad-deploy-ledger-pool

**Root cause:** BAD_CHANGE in ledger-service deploy 2.7.0 (LEDGER_DB_POOL=1, SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT=250)  
**Onset:** 2026-12-19T04:33:36.804Z  
**Confidence:** HIGH  
**Investigator:** rules-v1

## Summary

A change to ledger-service (2.7.0) caused the incident.

## What happened

ledger-service 2.7.0 went out at 2026-12-19T04:33:36Z. From 2026-12-19T04:33:36.804Z LOG WARN TransferProcessor: Posting outcome unknown transferId=* cause=* errorCode=* [TRANSFER_POSTING_UNKNOWN]{service=transfer-service} rose from 0 to 1930 at 2026-12-19T04:33:36.804Z; METRIC circuit_breaker_state{name=ledger-service,state=open} rose from 0 to 1 at 2026-12-19T04:33:51Z; METRIC db_connection_timeouts_rate{service=ledger-service} rose from 0 to 2 at 2026-12-19T04:33:51Z. Calls into ledger-service failed or waited, so callers saw errors or unknown outcomes.

## Customer impact

about 404 transfers failed with TRANSFER_DEPENDENCY_UNAVAILABLE; up to 14753 transfers waited with an unknown posting outcome (money not lost; settled by re-post); events reached downstream consumers up to 176 s late.

## Evidence

- Deploy of ledger-service 2.7.0 started at 2026-12-19T04:33:36Z, before the first symptom at 2026-12-19T04:33:36.804Z; config change: LEDGER_DB_POOL=1, SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT=250 (`deploy:1`)
- After the deploy: LOG WARN TransferProcessor: Posting outcome unknown transferId=* cause=* errorCode=* [TRANSFER_POSTING_UNKNOWN]{service=transfer-service} rose from 0 to 1930 at 2026-12-19T04:33:36.804Z (`log:18960`, `log:18961`, `log:18962`)
- After the deploy: METRIC circuit_breaker_state{name=ledger-service,state=open} rose from 0 to 1 at 2026-12-19T04:33:51Z (`metric:circuit_breaker_state{name=ledger-service,state=open}`)
- After the deploy: METRIC db_connection_timeouts_rate{service=ledger-service} rose from 0 to 2 at 2026-12-19T04:33:51Z (`metric:db_connection_timeouts_rate{service=ledger-service}`)
- After the deploy: METRIC db_pool_max{service=ledger-service} fell from 10 to 1 at 2026-12-19T04:33:51Z (`metric:db_pool_max{service=ledger-service}`)
- After the deploy: METRIC transfer_outcomes_rate{outcome=posting_unknown} rose from 0 to 82.400 at 2026-12-19T04:33:51Z (`metric:transfer_outcomes_rate{outcome=posting_unknown}`)
- After the deploy: METRIC transfer_posting_unknown{} rose from 0 to 14753 at 2026-12-19T04:33:51Z (`metric:transfer_posting_unknown{}`)
- Follow-up deploy ledger-service 2.7.1 at 2026-12-19T04:36:36Z; some symptoms continued (`deploy:2`)

## Ruled out

- **Deploy account-service 1.4.1**: Only a short blip while it rolled out (METRIC transfer_failures_rate{failureCode=TRANSFER_DEPENDENCY_UNAVAILABLE} rose from 0 to 31.708 at 2026-12-19T04:33:11Z), cleared by 2026-12-19T04:33:51Z; the incident's symptoms start after ledger-service 2.7.0. Worth a separate look: a single-instance restart should not fail transfers. (`deploy:0`, `metric:transfer_failures_rate{failureCode=TRANSFER_DEPENDENCY_UNAVAILABLE}`, `metric:transfer_outcomes_rate{outcome=failed}`)

## Next steps (for humans; the agent is read-only)

- Roll back ledger-service 2.7.0 if it is still live.
- Add a pre-deploy check for the changed settings (LEDGER_DB_POOL=1, SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT=250).
