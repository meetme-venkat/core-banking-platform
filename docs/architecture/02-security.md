# Security and trust boundaries

## Identity

- Users: OAuth2/OIDC access tokens (JWT, RS256), validated at the api-gateway **and again** in each service (gateway is not the only boundary, Prompt 09).
- Services: client-credentials JWTs with a `svc:<name>` subject and narrow scopes (`ledger:post`, `account:read-status`, ...). Locally a Keycloak realm issues both.
- Scopes are checked per endpoint with `@PreAuthorize`. Ownership checks (a user may only see their own accounts) happen in the service, using `partyId` from the token.

## Trust boundaries

```
internet ─▶ [api-gateway] ─▶ services ─▶ own Postgres
                             services ─▶ Kafka (ACL: produce own topics, consume subscribed)
provider sandbox ─▶ [payment-service webhook, HMAC-signed, replay window 5 min]
```

- Gateway strips client-supplied `X-User-*`, `X-Correlation-Id` spoofing is limited to format validation; trusted identity comes only from the validated token.
- Each service has its own DB user with rights on its own schema only. No cross-schema grants.
- Kafka ACLs per service principal. The RCA agent gets describe-only rights.
- Secrets come from the environment (Kubernetes Secrets / local `.env` excluded from git). Nothing in the repo.

## PII and sensitive data

| Class | Examples | Logs / traces / events | Storage |
|---|---|---|---|
| Secret | JWTs, API keys, DB passwords | Never | Secret store only |
| Sensitive identifier | Account number, card PAN, IBAN | Masked: last 4 (`********9012`) | Encrypted column where stored |
| Personal | Names, emails, phone, address | Never in logs; events carry references only | Owned by services that need them (notification preferences) |
| Internal reference | accountId, transferId, partyId | Allowed (partyId hashed in logs, Prompt 01 §10) | Plain |

A shared masking rule list is implemented per service (no shared library, ADR-001) and covered by tests that scan log output for forbidden patterns.
