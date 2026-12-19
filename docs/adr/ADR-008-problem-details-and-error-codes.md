# ADR-008: RFC 9457 problem details with stable error codes

Status: Accepted (2026-12-19)

## Decision
Every error response is `application/problem+json` with a stable `errorCode` and the `correlationId`. The same `errorCode` is logged. Codes are documented per service and never repurposed.

## Why
One code joins the client's error, the log line, the metric and the RCA agent's evidence.
