package com.corebanking.rca.rules;

import com.corebanking.rca.analysis.Anomaly;
import com.corebanking.rca.analysis.Detectors;
import com.corebanking.rca.analysis.Signals;
import com.corebanking.rca.evidence.Bundle;
import com.corebanking.rca.evidence.Bundle.Deploy;
import com.corebanking.rca.report.RcaReport;
import com.corebanking.rca.report.RcaReport.Category;
import com.corebanking.rca.report.RcaReport.Claim;
import com.corebanking.rca.report.RcaReport.Confidence;
import com.corebanking.rca.report.RcaReport.RuledOut;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Deterministic baseline investigator: no model, same evidence. It is the floor the LLM investigator has to beat,
 * and the fallback when the model's answer fails validation.
 */
public final class RulesInvestigator {

    public static final String NAME = "rules-v1";

    public RcaReport investigate(Bundle bundle) {
        return investigate(bundle, Detectors.run(bundle));
    }

    public RcaReport investigate(Bundle bundle, List<Anomaly> anomalies) {
        String id = bundle.incident().id();
        List<Anomaly> bad = anomalies.stream().filter(Signals::bad).toList();
        if (bad.isEmpty()) {
            return noIncident(bundle, anomalies);
        }
        Instant onset = bad.stream().map(Anomaly::onset).min(Comparator.naturalOrder()).orElseThrow();

        // 1. Ledger invariants beat everything: money correctness first.
        List<Anomaly> integrity = bad.stream().filter(a -> a.subject().equals("ledger_invariant_violations")).toList();
        if (!integrity.isEmpty()) {
            return report(id, Category.DATA_INTEGRITY, "ledger-service", "Ledger invariant violations detected.",
                    "The ledger's invariant monitor reports balances that don't match their entries.", integrity.getFirst().onset(),
                    claims(integrity, "Ledger invariant violated"), List.of(), impact(bundle, bad, onset),
                    List.of("Freeze postings on affected accounts and run reconciliation before anything else."));
        }

        // 2. A change that went out just before the symptoms, on the component that shows them.
        Map<Deploy, List<Anomaly>> deployHits = new LinkedHashMap<>();
        for (Deploy d : bundle.deploys()) {
            List<Anomaly> hits = bad.stream().filter(a -> touches(a, d.service()))
                    .filter(a -> !a.onset().isBefore(d.ts()) && Duration.between(d.ts(), a.onset()).toSeconds() <= 180)
                    .filter(a -> a.last() != null && Duration.between(d.finished(), a.last()).toSeconds() > 60)
                    .toList();
            if (!hits.isEmpty()) {
                deployHits.put(d, hits);
            }
        }
        if (!deployHits.isEmpty()) {
            Deploy blamed = deployHits.keySet().stream()
                    .max(Comparator.comparingInt((Deploy d) -> configMatches(d, deployHits.get(d)) * 100 + deployHits.get(d).size()))
                    .orElseThrow();
            List<Anomaly> hits = deployHits.get(blamed);
            Instant changeOnset = hits.stream().map(Anomaly::onset).min(Comparator.naturalOrder()).orElse(onset);
            return badChange(bundle, blamed, hits, bad, changeOnset);
        }

        // 3. Broker: outbox backlog in several services at once while transfers keep completing.
        List<Anomaly> outbox = bad.stream().filter(a -> a.subject().startsWith("outbox_")).toList();
        Set<String> outboxServices = outbox.stream().map(a -> a.label("service")).filter(Objects::nonNull).collect(Collectors.toSet());
        List<Anomaly> customerFacing = bad.stream().filter(a -> a.subject().startsWith("transfer_")).toList();
        // A cause comes before its effects: a backlog that starts minutes after other symptoms is a consequence
        // (for example the surge when stuck work is re-posted), unless the producers themselves log publish errors.
        Instant outboxOnset = outbox.stream().map(Anomaly::onset).min(Comparator.naturalOrder()).orElse(null);
        boolean publishErrors = bad.stream().anyMatch(a -> a.kind() == Anomaly.Kind.LOG && "kafka".equals(Signals.component(a)));
        boolean outboxFirst = outboxOnset != null && !outboxOnset.isAfter(onset.plusSeconds(60));
        if ((outboxFirst || publishErrors) && (outboxServices.size() >= 2 || (!outbox.isEmpty() && customerFacing.isEmpty()))) {
            return kafka(bundle, outbox, bad, onset, outboxServices);
        }

        // 4. A dependency of transfer-service: who do the breakers, errors and failure codes point at?
        Map<String, List<Anomaly>> byComponent = new LinkedHashMap<>();
        bad.forEach(a -> {
            String c = Signals.component(a);
            if (c != null && !c.equals("kafka") && !c.equals("transfer-service")) {
                byComponent.computeIfAbsent(c, k -> new ArrayList<>()).add(a);
            }
        });
        if (!byComponent.isEmpty()) {
            String dep = byComponent.entrySet().stream().max(Comparator.comparingInt(e -> e.getValue().size())).orElseThrow().getKey();
            return dependency(bundle, dep, byComponent.get(dep), bad, onset);
        }

        return report(id, Category.INCONCLUSIVE, "unknown", "Symptoms found but no single component explains them.",
                "See the evidence list.", onset, claims(bad, "Anomaly"), List.of(), impact(bundle, bad, onset),
                List.of("Escalate to the owning teams with the evidence list."));
    }

    // ---- hypotheses ----

    private RcaReport badChange(Bundle bundle, Deploy d, List<Anomaly> hits, List<Anomaly> bad, Instant onset) {
        List<Claim> claims = new ArrayList<>();
        String config = d.configChanges().entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(", "));
        claims.add(new Claim("Deploy of %s %s started at %s, before the first symptom at %s; config change: %s"
                .formatted(d.service(), d.version(), d.ts(), onset, config.isEmpty() ? "none" : config), List.of(d.id())));
        claims.addAll(claims(hits, "After the deploy"));
        bundle.deploys().stream().filter(x -> x.service().equals(d.service()) && x.ts().isAfter(d.ts())).findFirst()
                .ifPresent(next -> {
                    long after = hits.stream().filter(a -> a.last() != null && a.last().isAfter(next.finished().plusSeconds(60))).count();
                    claims.add(new Claim("Follow-up deploy %s %s at %s; %s".formatted(next.service(), next.version(), next.ts(),
                            after == 0 ? "symptoms cleared after it" : "some symptoms continued"), List.of(next.id())));
                });
        List<RuledOut> ruled = new ArrayList<>();
        for (Deploy other : bundle.deploys()) {
            if (other != d && !other.service().equals(d.service())) {
                List<Anomaly> blip = bad.stream().filter(a -> !a.onset().isBefore(other.ts())
                        && !a.onset().isAfter(other.finished().plusSeconds(30)) && a.last() != null
                        && !a.last().isAfter(other.finished().plusSeconds(60))).toList();
                List<String> ids = new ArrayList<>(List.of(other.id()));
                blip.stream().limit(2).forEach(a -> ids.add(a.evidenceId()));
                ruled.add(new RuledOut("Deploy %s %s".formatted(other.service(), other.version()), blip.isEmpty()
                        ? "No lasting symptom on %s after it; the incident's symptoms start after %s %s".formatted(other.service(), d.service(), d.version())
                        : "Only a short blip while it rolled out (%s), cleared by %s; the incident's symptoms start after %s %s. Worth a "
                                .formatted(blip.getFirst().describe(), blip.stream().map(Anomaly::last).max(Comparator.naturalOrder()).orElseThrow(),
                                        d.service(), d.version())
                                + "separate look: a single-instance restart should not fail transfers.", ids));
            }
        }
        ruled.addAll(healthy(bundle, bad, "outbox_pending", "Kafka / event publishing", "Outbox backlog stayed at its baseline"));
        String component = d.service() + " deploy " + d.version() + (config.isEmpty() ? "" : " (" + config + ")");
        String mechanism = "%s %s went out at %s. From %s %s. Calls into %s failed or waited, so callers saw errors or unknown outcomes."
                .formatted(d.service(), d.version(), d.ts(), onset, hits.stream().map(Anomaly::describe).limit(3)
                        .collect(Collectors.joining("; ")), d.service());
        return report(bundle.incident().id(), Category.BAD_CHANGE, component,
                "A change to %s (%s) caused the incident.".formatted(d.service(), d.version()), mechanism, onset, claims, ruled,
                impact(bundle, bad, onset),
                List.of("Roll back %s %s if it is still live.".formatted(d.service(), d.version()),
                        "Add a pre-deploy check for the changed settings (%s).".formatted(config.isEmpty() ? "image only" : config)));
    }

    private RcaReport kafka(Bundle bundle, List<Anomaly> outbox, List<Anomaly> bad, Instant onset, Set<String> services) {
        List<Claim> claims = new ArrayList<>(claims(outbox, "Outbox backlog"));
        List<Anomaly> logs = bad.stream().filter(a -> a.kind() == Anomaly.Kind.LOG && "kafka".equals(Signals.component(a))).toList();
        claims.addAll(claims(logs, "Publish errors"));
        List<RuledOut> ruled = new ArrayList<>(healthy(bundle, bad, "transfer_failures_rate", "Transfer processing",
                "No new transfer failure codes: requests kept completing"));
        ruled.addAll(deploysRuledOut(bundle, onset));
        Instant start = logs.stream().map(Anomaly::onset).min(Comparator.naturalOrder()).orElse(onset);
        return report(bundle.incident().id(), Category.INFRASTRUCTURE_UNAVAILABLE, "kafka",
                "Event publishing to Kafka stopped; outbox rows piled up in %s.".formatted(String.join(", ", new java.util.TreeSet<>(services))),
                "The Kafka broker stopped accepting produce requests. Each service's outbox relay kept failing to publish, so events "
                        + "waited in the outbox. Transfers themselves completed because posting does not depend on Kafka; downstream "
                        + "consumers saw the events late, and once the broker returned they were delivered at least once (duplicates "
                        + "share an eventId).",
                start.isBefore(onset) ? start : onset, claims, ruled, impact(bundle, bad, onset),
                List.of("Restore the broker; confirm the outbox drains to baseline.",
                        "Check consumers de-duplicate on eventId for the backlog window."));
    }

    private RcaReport dependency(Bundle bundle, String dep, List<Anomaly> hits, List<Anomaly> bad, Instant onset) {
        List<Anomaly> clientLatency = hits.stream().filter(a -> a.subject().equals("http_client_p99_seconds") && a.peak() >= 1.0).toList();
        List<Anomaly> depOwn = bad.stream().filter(a -> dep.equals(a.label("service"))).toList();
        boolean depDown = depOwn.stream().anyMatch(a -> a.subject().equals("up"));
        boolean depServerErrors = depOwn.stream().anyMatch(a -> a.subject().startsWith("http_server_") || a.subject().startsWith("db_"));
        boolean timeouts = hits.stream().anyMatch(a -> a.subject().toUpperCase(Locale.ROOT).contains("UNKNOWN")
                || a.kind() == Anomaly.Kind.LOG && a.subject().contains("unknown"));
        boolean scraped = bundle.metrics().getOrDefault("up", List.of()).stream().anyMatch(s -> s.labels().contains(dep));

        Category category;
        String component;
        String mechanism;
        List<RuledOut> ruled = new ArrayList<>();
        if (!clientLatency.isEmpty() && !depDown) {
            category = Category.DEPENDENCY_LATENCY;
            if (scraped && !depServerErrors) {
                component = "network path transfer-service -> " + dep;
                ruled.addAll(healthyFor(bundle, bad, "http_server_p99_seconds", "service=" + dep, dep + " itself",
                        "Its own server latency stayed at baseline while callers waited, so the delay is between the services"));
            } else {
                component = dep;
            }
            mechanism = "Calls from transfer-service to %s became slow (client p99 up to %.1f s). Requests hit the client timeout; "
                    .formatted(dep, clientLatency.stream().mapToDouble(Anomaly::peak).max().orElse(0))
                    + (dep.equals("ledger-service") ? "transfer-service could not tell whether the posting happened, so it parked "
                    + "transfers as POSTING_UNKNOWN and settled them later by idempotent re-post." : "the breaker opened and callers failed fast.");
        } else if (timeouts && scraped && !depDown && !depServerErrors) {
            category = Category.DEPENDENCY_LATENCY;
            component = "network path transfer-service -> " + dep;
            mechanism = "Calls to %s timed out while %s itself stayed healthy, so requests were slow or lost on the way. ".formatted(dep, dep)
                    + "Outcomes became unknown and the breaker opened.";
            ruled.addAll(healthyFor(bundle, bad, "http_server_p99_seconds", "service=" + dep, dep + " itself",
                    "Its own server latency stayed at baseline while callers timed out"));
        } else {
            category = Category.DEPENDENCY_DOWN;
            component = dep;
            mechanism = "%s stopped answering. transfer-service's calls failed%s, so transfers that needed it failed or waited."
                    .formatted(dep, hits.stream().anyMatch(a -> a.subject().equals("circuit_breaker_state")) ? " and its circuit breaker opened" : "");
        }
        ruled.addAll(healthy(bundle, bad, "outbox_pending", "Kafka / event publishing", "Outbox backlog stayed at its baseline"));
        ruled.addAll(lateBacklog(bad, onset));
        ruled.addAll(deploysRuledOut(bundle, onset));
        String failClosed = dep.equals("fraud-risk-service") ? " Risk is fail-closed, so nothing was posted without a decision." : "";
        return report(bundle.incident().id(), category, component, "%s %s.%s".formatted(component,
                        category == Category.DEPENDENCY_DOWN ? "was unavailable" : "was slow", failClosed), mechanism, onset,
                claims(hits, "Points at " + dep), ruled, impact(bundle, bad, onset),
                List.of("Restore %s (%s).".formatted(dep, category == Category.DEPENDENCY_DOWN ? "health, restarts, capacity" : "latency on the path"),
                        "Confirm POSTING_UNKNOWN transfers drain to zero after recovery."));
    }

    private RcaReport noIncident(Bundle bundle, List<Anomaly> anomalies) {
        List<Anomaly> bad = List.of();
        List<RuledOut> ruled = new ArrayList<>();
        ruled.addAll(healthy(bundle, bad, "transfer_failures_rate", "Transfer failures", "Only expected business rejections, at baseline"));
        ruled.addAll(healthy(bundle, bad, "outbox_pending", "Kafka / event publishing", "Outbox backlog stayed at its baseline"));
        ruled.addAll(healthy(bundle, bad, "circuit_breaker_state", "Dependencies of transfer-service", "Breakers stayed closed"));
        ruled.addAll(deploysRuledOut(bundle, bundle.incident().pagedAt()));
        List<Claim> claims = new ArrayList<>();
        anomalies.stream().limit(3).forEach(a -> claims.add(new Claim("Load-only change, no symptom: " + a.describe(), a.samples())));
        if (claims.isEmpty()) {
            bundle.metrics().getOrDefault("transfer_outcomes_rate", List.of()).stream().findFirst()
                    .ifPresent(s -> claims.add(new Claim("Transfer outcomes stayed at baseline", List.of(s.id()))));
        }
        return new RcaReport(bundle.incident().id(), Category.NO_INCIDENT, "none",
                "No fault found: error rates, latency, backlogs and breakers stayed at baseline.",
                "Nothing in the window departs from the baseline in a way customers would notice.", null,
                claims.isEmpty() ? Confidence.LOW : Confidence.MEDIUM, claims, ruled, "No customer impact seen.",
                List.of("Check the alert or report that triggered the page; it may be a false alarm or outside this window."), NAME);
    }

    // ---- helpers ----

    private static boolean touches(Anomaly a, String service) {
        return service.equals(a.label("service")) || service.equals(Signals.component(a));
    }

    private static int configMatches(Deploy d, List<Anomaly> hits) {
        int n = 0;
        for (String key : d.configChanges().keySet()) {
            String k = key.toUpperCase(Locale.ROOT);
            for (Anomaly a : hits) {
                if ((k.contains("POOL") || k.contains("HIKARI") || k.contains("DATASOURCE")) && a.subject().startsWith("db_")
                        || k.contains("TIMEOUT") && (a.subject().contains("timeout") || a.subject().contains("p99"))) {
                    n++;
                }
            }
        }
        return n;
    }

    /** Like healthy(), for the series of one family whose labels contain a filter (e.g. one service). */
    private List<RuledOut> healthyFor(Bundle bundle, List<Anomaly> bad, String metric, String labelFilter, String candidate, String reason) {
        List<String> ids = bundle.metrics().getOrDefault(metric, List.of()).stream().filter(x -> x.labels().contains(labelFilter))
                .map(Bundle.Series::id).toList();
        if (ids.isEmpty() || bad.stream().anyMatch(a -> ids.contains(a.evidenceId()))) {
            return List.of();
        }
        return List.of(new RuledOut(candidate, reason, ids.stream().limit(2).toList()));
    }

    private static List<RuledOut> lateBacklog(List<Anomaly> bad, Instant onset) {
        List<Anomaly> outbox = bad.stream().filter(a -> a.subject().equals("outbox_pending")).toList();
        if (outbox.isEmpty()) {
            return List.of();
        }
        Instant first = outbox.stream().map(Anomaly::onset).min(Comparator.naturalOrder()).orElseThrow();
        if (!first.isAfter(onset.plusSeconds(60))) {
            return List.of();
        }
        return List.of(new RuledOut("Kafka / event publishing",
                "The outbox backlog began at %s, %d s after the first symptom, with no publish errors: a consequence (the burst of "
                        .formatted(first, java.time.Duration.between(onset, first).toSeconds())
                        + "events when held-up work completed), not the cause", outbox.stream().map(Anomaly::evidenceId).limit(2).toList()));
    }

    private List<RuledOut> deploysRuledOut(Bundle bundle, Instant onset) {
        return bundle.deploys().stream().map(d -> new RuledOut("Deploy %s %s".formatted(d.service(), d.version()),
                d.ts().isAfter(onset) ? "Went out after the symptoms started" : "%s shows no lasting symptom after it".formatted(d.service()),
                List.of(d.id()))).toList();
    }

    /** Cites series of a family that stayed normal; says nothing if any of them was a symptom. */
    private List<RuledOut> healthy(Bundle bundle, List<Anomaly> bad, String metric, String candidate, String reason) {
        if (bad.stream().anyMatch(a -> a.subject().equals(metric))) {
            return List.of();
        }
        List<String> ids = bundle.metrics().getOrDefault(metric, List.of()).stream().map(Bundle.Series::id).limit(2).toList();
        return ids.isEmpty() ? List.of() : List.of(new RuledOut(candidate, reason, ids));
    }

    private static List<Claim> claims(List<Anomaly> list, String prefix) {
        return list.stream().limit(6).map(a -> new Claim(prefix + ": " + a.describe(), a.samples())).toList();
    }

    private static String impact(Bundle bundle, List<Anomaly> bad, Instant onset) {
        Instant end = bundle.incident().windowEnd();
        List<String> parts = new ArrayList<>();
        bad.stream().filter(a -> a.subject().equals("transfer_failures_rate")).forEach(a -> parts.add(
                "about %d transfers failed with %s".formatted(Signals.integrate(bundle, a.evidenceId(), onset, end), a.label("failureCode"))));
        bad.stream().filter(a -> a.subject().equals("transfer_posting_unknown")).findFirst().ifPresent(a -> parts.add(
                "up to %d transfers waited with an unknown posting outcome (money not lost; settled by re-post)".formatted(Math.round(a.peak()))));
        bad.stream().filter(a -> a.subject().equals("outbox_oldest_age_seconds")).max(Comparator.comparingDouble(Anomaly::peak))
                .ifPresent(a -> parts.add("events reached downstream consumers up to %d s late".formatted(Math.round(a.peak()))));
        return parts.isEmpty() ? "No direct customer impact measured." : String.join("; ", parts) + ".";
    }

    private static RcaReport report(String id, Category category, String component, String summary, String mechanism, Instant onset,
                                    List<Claim> claims, List<RuledOut> ruled, String impact, List<String> remediation) {
        Set<String> kinds = new LinkedHashSet<>();
        claims.forEach(c -> c.evidenceIds().forEach(e -> kinds.add(e.substring(0, e.indexOf(':')))));
        Confidence confidence = kinds.size() >= 2 ? Confidence.HIGH : Confidence.MEDIUM;
        return new RcaReport(id, category, component, summary, mechanism, onset == null ? null : onset.toString(), confidence, claims,
                ruled, impact, remediation, NAME);
    }
}
