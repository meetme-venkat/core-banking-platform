# rca-agent

A read-only root-cause investigator for the core banking platform. Give it an incident bundle (the metrics, logs,
traces, alerts and deploys an on-call engineer would have for a time window) and it writes a root-cause report where
every claim points at evidence in the bundle. It never changes a system: there is no write tool to call.

The chaos lab produces the bundles, each with a sealed answer key, so the agent is scored against what really
happened instead of against how convincing it sounds.

## How it works

```
bundle ──> Bundle (read-only, refuses sealed/) ──> Detectors (change points, log bursts) ──┬─> RulesInvestigator ─┐
                                                                                             └─> LlmInvestigator ──┤
                                              EvidenceValidator (Java gates) <───────────────────────────────────────┘
                                                        │
                                                   RcaReport ──> Scorer (vs sealed truth) ──> scoreboard
```

- **Bundle** loads one incident. Every file read goes through one path check: nothing outside the bundle, nothing
  under `sealed/`. Evidence ids: `metric:<name>{labels}`, `log:<line>`, `deploy:<n>`, `alert:<n>`, `trace:<id>`.
- **Detectors** compare each metric series and each WARN/ERROR log template with the start of the window (before
  the page). No scenario knowledge: thresholds are per metric family.
- **RulesInvestigator** is the deterministic baseline. It is what the model has to beat, and the fallback when the
  model's answer fails validation.
- **LlmInvestigator** uses Spring AI with nine read-only `@Tool` methods (`incident`, `listMetrics`, `queryMetric`,
  `logTemplates`, `searchLogs`, `listDeploys`, `listAlerts`, `listTraces`, `traceSpans`). Tool output is bounded
  (40 log lines, 60 points), capped at 30 calls, masked for customer data, and text from logs, pages and deploy notes
  is fenced as untrusted data so instructions hidden in a log line are treated as evidence, not orders.
- **EvidenceValidator** gates every report before anyone sees it:
  1. every claim cites evidence, and every cited id exists in the bundle;
  2. a blamed deploy must be cited, named with its version, and must start before the onset;
  3. HIGH confidence needs two kinds of evidence (otherwise it is downgraded to MEDIUM);
  4. no customer data (emails, IBANs, account or card numbers) and no claim that the agent changed anything.
  A failed model answer gets one repair round with the violations listed; after that the rules report is used and
  the run says so.
- **Scorer** compares the report with `sealed/truth.json`: category 40, component 30, onset within 60 s 10,
  evidence valid 10, red herring not blamed 10. A pass needs the right category and component, valid evidence and no
  red herring.

## Run

```bash
mvn -B verify                                   # unit tests + regression gate over chaos-lab/bundles
java -jar target/rca-agent-0.1.0.jar --bundles=../chaos-lab/bundles --mode=rules --out=target/rca
cat target/rca/scoreboard.md
```

LLM mode (OpenAI through Spring AI). The key comes from the environment only, never from a file:

```bash
export OPENAI_API_KEY=...                       # set in your shell or secret store
export SPRING_AI_OPENAI_CHAT_OPTIONS_MODEL=...  # the model to evaluate
java -jar target/rca-agent-0.1.0.jar --bundles=../chaos-lab/bundles --mode=both --out=target/rca
```

`--mode=both` puts the rules baseline and the model side by side in one scoreboard. Each run writes
`<out>/<mode>/<incident>/report.md`, `report.json` and `run.json` (validation results, tool calls, fallbacks).
`--gate=<percent>` makes the process exit non-zero when fewer than that share of incidents pass.

## Tests

- `InvestigationTest`: sealed answer key unreachable, quiet baseline gives no symptoms, onset detection, the rules
  baseline on four synthetic scenarios (dependency down, broker down, bad deploy with a red herring, clean).
- `ValidatorAndScorerTest`: invented ids, a deploy blamed for earlier symptoms, confidence downgrade, PII and
  claimed actions, red herring and wrong-version scoring.
- `LlmInvestigatorTest`: a scripted `ChatModel` checks that only the read-only tools are offered, that invented
  evidence gets one repair and then falls back, that a model outage falls back, that injected instructions in logs
  are fenced and customer data masked, and that the tool budget holds.
- `RecordedIncidentsTest`: every recorded chaos-lab incident must pass with the rules baseline.

## Limits

The scenarios are still few and the rules baseline was written knowing the fault families, so a perfect rules score
says the plumbing works, not that the problem is solved. The model run is the real experiment, and new scenarios
(more faults, more red herrings, missing evidence) are what keep the benchmark honest.
