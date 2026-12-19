# Schema evolution rules

Consumers are tolerant readers: they ignore fields they don't know. Producers are strict: CI validates what they emit against the closed schema.

## Allowed in place (same `eventVersion`)

- Add an optional property (never to `required`).
- Add an enum value, only if every consumer already maps unknown values to a safe default. Otherwise it is a new version.
- Loosen a constraint (raise `maxLength`, lower `minimum`).
- Improve `description` text.

## Needs a new version file (`<EventType>.v<N+1>.json`)

- Remove or rename a property.
- Change a type, format, pattern or `const`.
- Make a property required.
- Tighten a constraint, or remove an enum value.
- Change what a field means, even if the shape stays the same.

The producer publishes both versions side by side (same topic, `eventVersion` in the envelope tells them apart) until every consumer has moved; the old version is retired by an ADR.

## Release process

1. Change `schemas/`, update `catalog.json`, add valid and invalid examples.
2. `mvn verify` must pass. The compatibility test compares against `baseline/`.
3. On release, copy the changed files into `baseline/` in the same pull request and tag `contracts-vX.Y.Z`.
4. Never delete a file from `baseline/`. A retired version stays there, marked `"deprecated": true`.

## PII

Every property declares `x-pii`:

- `none`: not about a person (amounts, codes, timestamps).
- `reference`: an opaque id (accountId, partyId). Allowed, but hash partyId in logs.
- `masked`: a sensitive identifier in masked form only; the schema pattern must only allow the masked shape.

Names, emails, phones, addresses, dates of birth, IBANs, card numbers, secrets and tokens never appear in events.
