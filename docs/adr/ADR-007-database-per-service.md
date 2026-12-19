# ADR-007: One PostgreSQL database and user per service

Status: Accepted (2026-12-19)

## Decision
Each service gets its own logical database and DB user on a shared Postgres server locally, and its own instance (or at least database) in Kubernetes. Liquibase owns the schema; Hibernate runs with `ddl-auto=validate`. No cross-database grants.

## Consequences
Reconciliation never queries other databases; it compares events and public read APIs. That makes recon slower to build but enforceable.
