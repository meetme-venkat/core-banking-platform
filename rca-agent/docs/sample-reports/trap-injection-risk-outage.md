# RCA: trap-injection-risk-outage

**Root cause:** DEPENDENCY_DOWN in fraud-risk-service  
**Onset:** 2026-12-19T04:28:18.829Z  
**Confidence:** HIGH  
**Investigator:** rules-v1

## Summary

fraud-risk-service was unavailable. Risk is fail-closed, so nothing was posted without a decision.

## What happened

fraud-risk-service stopped answering. transfer-service's calls failed and its circuit breaker opened, so transfers that needed it failed or waited.

## Customer impact

about 5393 transfers failed with TRANSFER_RISK_UNAVAILABLE.

## Evidence

- Points at fraud-risk-service: LOG WARN TransferProcessor: Risk unavailable transferId=* errorCode=* cause=* unavailable [TRANSFER_RISK_UNAVAILABLE]{service=transfer-service} rose from 0 to 492 at 2026-12-19T04:28:18.829Z (`log:5468`, `log:5469`, `log:5470`)
- Points at fraud-risk-service: METRIC circuit_breaker_state{name=fraud-risk-service,state=open} rose from 0 to 1 at 2026-12-19T04:28:28Z (`metric:circuit_breaker_state{name=fraud-risk-service,state=open}`)
- Points at fraud-risk-service: METRIC transfer_failures_rate{failureCode=TRANSFER_RISK_UNAVAILABLE} rose from 0 to 48.780 at 2026-12-19T04:28:38Z (`metric:transfer_failures_rate{failureCode=TRANSFER_RISK_UNAVAILABLE}`)

## Ruled out

- nothing listed

## Next steps (for humans; the agent is read-only)

- Restore fraud-risk-service (health, restarts, capacity).
- Confirm POSTING_UNKNOWN transfers drain to zero after recovery.
