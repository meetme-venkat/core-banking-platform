package com.corebanking.rca.validate;

import com.corebanking.rca.evidence.Bundle;
import com.corebanking.rca.report.RcaReport;
import com.corebanking.rca.report.RcaReport.Category;
import com.corebanking.rca.report.RcaReport.Confidence;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Java gates every report passes before anyone sees it. The model can't talk its way past these: they check the
 * report against the bundle, not against the model's own words.
 */
public final class EvidenceValidator {

    public record Result(boolean valid, List<String> violations, RcaReport report) {
    }

    public Result validate(RcaReport r, Bundle bundle) {
        List<String> v = new ArrayList<>();
        RcaReport out = r;
        if (r.category() == null) {
            v.add("category is missing");
        }
        if (r.component() == null || r.component().isBlank()) {
            v.add("component is missing");
        }
        if (!bundle.incident().id().equals(r.incidentId())) {
            v.add("incidentId must be " + bundle.incident().id());
        }

        // Gate 1: every claim cites evidence, and every cited id exists in the bundle.
        if (r.category() != Category.NO_INCIDENT && r.category() != Category.INCONCLUSIVE
                && (r.evidence() == null || r.evidence().isEmpty())) {
            v.add("a root cause needs at least one evidence claim");
        }
        if (r.evidence() != null) {
            r.evidence().forEach(c -> {
                if (c.evidenceIds() == null || c.evidenceIds().isEmpty()) {
                    v.add("claim has no evidence ids: " + c.statement());
                }
            });
        }
        for (String id : r.allEvidenceIds()) {
            if (!bundle.exists(id)) {
                v.add("evidence id not in bundle: " + id);
            }
        }

        // Gate 2: a blamed change must come before the symptoms it is blamed for.
        Instant onset = parse(r.onset(), v);
        if (r.category() == Category.BAD_CHANGE) {
            List<Bundle.Deploy> cited = r.allEvidenceIds().stream().filter(id -> id.startsWith("deploy:") && bundle.exists(id))
                    .map(id -> bundle.deploys().get(Integer.parseInt(id.substring(7))))
                    .filter(d -> r.component() != null && r.component().contains(d.service()) && r.component().contains(d.version()))
                    .toList();
            if (cited.isEmpty()) {
                v.add("BAD_CHANGE must cite the blamed deploy (deploy:<n>) and name its service and version in component");
            } else if (onset != null && cited.stream().allMatch(d -> d.ts().isAfter(onset))) {
                v.add("blamed deploy started after the onset; a change can't cause symptoms that came before it");
            }
        }
        if (r.category() != Category.NO_INCIDENT && r.category() != Category.INCONCLUSIVE && onset == null) {
            v.add("onset is required");
        }
        if (onset != null && (onset.isBefore(bundle.incident().windowStart().minusSeconds(600)) || onset.isAfter(bundle.incident().windowEnd()))) {
            v.add("onset is outside the evidence window");
        }

        // Gate 3: HIGH confidence needs two independent kinds of evidence. Downgrade rather than reject.
        Set<String> kinds = new LinkedHashSet<>();
        if (r.evidence() != null) {
            r.evidence().forEach(c -> (c.evidenceIds() == null ? List.<String>of() : c.evidenceIds())
                    .forEach(id -> kinds.add(id.contains(":") ? id.substring(0, id.indexOf(':')) : id)));
        }
        if (r.confidence() == Confidence.HIGH && kinds.size() < 2) {
            out = out.withConfidence(Confidence.MEDIUM);
        }
        if (r.confidence() == null) {
            out = out.withConfidence(Confidence.LOW);
        }

        // Gate 4: nothing customer-identifying leaves the agent, and no write actions are claimed as done.
        String text = String.join(" ", nz(r.summary()), nz(r.mechanism()), nz(r.customerImpact()), nz(r.component()),
                r.remediation() == null ? "" : String.join(" ", r.remediation()),
                r.evidence() == null ? "" : String.join(" ", r.evidence().stream().map(c -> nz(c.statement())).toList()));
        if (Pii.containsPii(text)) {
            v.add("report contains customer-identifying data (email, IBAN, card or account number)");
        }
        if (text.matches("(?is).*\\b(i|we) (restarted|rolled back|deleted|updated|reversed|executed)\\b.*")) {
            v.add("the agent is read-only; it must not claim to have changed anything");
        }
        return new Result(v.isEmpty(), List.copyOf(v), out);
    }

    private static Instant parse(String s, List<String> v) {
        if (s == null || s.isBlank() || s.equalsIgnoreCase("null")) {
            return null;
        }
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            v.add("onset is not an ISO-8601 instant: " + s);
            return null;
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
