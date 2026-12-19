# ADR-001: One repository, independently built and deployed folders

Status: Accepted (2026-12-19)

## Context
Prompts 00 and 01 ask for independent repositories and forbid a parent multi-module build. The owner chose a single repository so the whole platform, the chaos lab and the RCA agent can be read and versioned together.

## Decision
One Git repository, `core-banking-platform`, where each service is a top-level folder that behaves like its own repository: own `pom.xml` with no parent and no root aggregator, own Dockerfile, database, Liquibase changelog, OpenAPI spec, CI workflow (path-filtered) and image tag. No folder may depend on another folder's code.

## Consequences
- The spirit of Prompt 00 (independent build, test, version and deploy; no source or database coupling) is kept and checked in CI: a job fails if any `pom.xml` references a sibling folder or a `<parent>` other than `spring-boot-starter-parent`.
- One clone shows everything; the RCA agent's evaluation can pin a single commit.
- Shared code is not allowed, so small utilities (masking, problem details) are duplicated on purpose.

## Reversal
Split with `git filter-repo --path services/<name>`; each folder already builds alone.
