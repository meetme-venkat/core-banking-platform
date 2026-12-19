# ADR-006: Money as integer minor units plus ISO 4217 currency

Status: Accepted (2026-12-19)

## Decision
APIs, events and databases carry money as `amountMinor` (64-bit integer) and `currency` (ISO 4217). In Java, a `Money` value object wraps `long` minor units and `Currency`, with arithmetic that refuses mixed currencies and checks overflow. Postgres columns are `BIGINT` with `CHECK (amount_minor > 0)` on posting legs.

## Why
No rounding drift, exact equality for debit = credit checks, no float bugs. Currencies with 3 decimals (e.g. BHD) still fit, using `Currency.getDefaultFractionDigits()`.
