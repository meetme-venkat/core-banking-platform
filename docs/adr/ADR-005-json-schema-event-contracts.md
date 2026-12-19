# ADR-005: JSON Schema (draft 2020-12) for event contracts

Status: Accepted (2026-12-19)

## Decision
Events are JSON with the common envelope; payloads are described by JSON Schema files in `contracts/`, one file per `eventType` and version. Compatibility (backward for consumers) is checked in CI by a contract test suite.

## Why not Avro
Avro with a schema registry is stronger for evolution, but adds a registry and binary payloads that are harder to read in an incident. JSON keeps events readable in Kafka tools and logs, which matters for the RCA agent. Revisit if volume grows.
