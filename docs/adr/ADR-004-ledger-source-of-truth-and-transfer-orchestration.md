# ADR-004: Ledger is the financial source of truth; transfers are orchestrated synchronously

Status: Accepted (2026-12-19)

## Decision
- ledger-service holds the only authoritative balances. account-service may keep a projection built from `PostingRecorded`, labelled with `asOf` and the last posting sequence, and rebuildable from the ledger.
- transfer-service orchestrates: account status checks, risk decision, then one ledger posting (both legs in one posting, so there is no two-phase debit/credit saga between services). Insufficient funds is decided by the ledger, under its own lock.
- A posting call with an unknown outcome is resolved by lookup or idempotent retry using `postingKey = transferId`.

## Why
A single atomic posting removes the hardest saga failure (debit done, credit lost). Synchronous orchestration keeps the user-facing result immediate; events still inform everyone else.

## Consequences
Transfers between banks (outbound) go through payment-service instead, which owns its own provider saga.
