# Repository structure

```
core-banking-platform/
├── README.md
├── docs/                       # Prompt 00: platform architecture, ADRs, plan
├── contracts/                  # Prompt 10: event schemas + compatibility tests (own pom)
├── services/
│   ├── account-service/        # each: own pom.xml (no parent), Dockerfile, Liquibase, openapi.yaml, README, docs/
│   ├── ledger-service/
│   ├── transfer-service/
│   ├── reconciliation-service/
│   ├── beneficiary-service/
│   ├── fraud-risk-service/
│   ├── payment-service/
│   ├── notification-service/
│   └── api-gateway/
├── platform/
│   ├── infrastructure/         # Prompt 12: compose/, k8s/, helm/
│   └── observability/          # Prompt 11
├── testing/
│   ├── integration-tests/      # Prompt 13 (own pom, uses only public APIs/events)
│   └── chaos-lab/              # Prompt 14 (ground truth stored outside the agent's reach)
├── rca-agent/                  # Prompt 15
└── .github/workflows/          # one workflow per folder, path-filtered
```

Rules (ADR-001):

- No root `pom.xml` and no parent POM. Every folder builds alone: `cd services/ledger-service && mvn verify`.
- No folder depends on another folder's code. Event payload classes are generated per service from `contracts/` schemas at build time (copied schema files, not a shared jar), or hand-written and validated against the schema in tests.
- Each service has its own database (`account_db`, `ledger_db`, ...), its own DB user and its own Liquibase changelog.
- Each workflow triggers only on its own path, builds its own image, and tags it `<service>:<git-sha>`.
- Package layout inside a service (hexagonal): `domain` (no Spring), `application` (use cases, ports), `adapter.in.web`, `adapter.in.messaging`, `adapter.out.persistence`, `adapter.out.messaging`, `adapter.out.http`, `config`.
