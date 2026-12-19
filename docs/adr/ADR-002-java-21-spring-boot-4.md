# ADR-002: Java 21 and Spring Boot 4.2

Status: Accepted (2026-12-19)

## Context
The prompts say "Java 21 + Spring Boot 3.x". Spring Boot 4.2 is current, and the owner's existing agent (refund-agent-guardrails) already runs on Boot 4.2.1 with Spring AI 2.1.

## Decision
Java 21 (LTS), Spring Boot 4.2.x, Spring Cloud Gateway for the gateway, Spring AI 2.1 for the RCA agent.

## Consequences
Jakarta EE 11 baseline, Spring Framework 7. Library choices must support Boot 4 (Resilience4j 2.x, Testcontainers 1.21+/2.x, Liquibase 4.x).

## Reversal
Downgrade per service to Boot 3.5 if a dependency blocks; no cross-service impact.
