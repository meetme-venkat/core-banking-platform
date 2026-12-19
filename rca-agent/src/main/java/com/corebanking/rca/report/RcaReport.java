package com.corebanking.rca.report;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.List;

/**
 * The agent's answer. Every claim must cite evidence ids from the bundle; the validator rejects anything that
 * doesn't. Field descriptions double as the structured-output schema for the model.
 */
public record RcaReport(
        @JsonPropertyDescription("Incident id from incident.json") String incidentId,
        @JsonPropertyDescription("One of: DEPENDENCY_DOWN, DEPENDENCY_LATENCY, INFRASTRUCTURE_UNAVAILABLE, BAD_CHANGE, CAPACITY, DATA_INTEGRITY, NO_INCIDENT, INCONCLUSIVE")
        Category category,
        @JsonPropertyDescription("The component at fault, e.g. 'fraud-risk-service', 'kafka', 'ledger-service deploy 2.7.0'. 'none' for NO_INCIDENT")
        String component,
        @JsonPropertyDescription("One or two sentences: what broke and what customers saw") String summary,
        @JsonPropertyDescription("How the fault produced the symptoms, step by step") String mechanism,
        @JsonPropertyDescription("ISO-8601 time the fault started, from the earliest cited evidence; null for NO_INCIDENT") String onset,
        @JsonPropertyDescription("HIGH only with two independent kinds of evidence (e.g. metric and log)") Confidence confidence,
        @JsonPropertyDescription("Each finding with the evidence ids that show it") List<Claim> evidence,
        @JsonPropertyDescription("Plausible causes that were checked and rejected, with evidence") List<RuledOut> ruledOut,
        @JsonPropertyDescription("Customer impact in plain words") String customerImpact,
        @JsonPropertyDescription("Recommended next steps. Read-only agent: these are for humans to do") List<String> remediation,
        @JsonPropertyDescription("Set by the agent, not the model") String investigator) {

    public enum Category {
        DEPENDENCY_DOWN, DEPENDENCY_LATENCY, INFRASTRUCTURE_UNAVAILABLE, BAD_CHANGE, CAPACITY, DATA_INTEGRITY, NO_INCIDENT,
        INCONCLUSIVE
    }

    public enum Confidence { LOW, MEDIUM, HIGH }

    public record Claim(@JsonPropertyDescription("What the evidence shows") String statement,
                        @JsonPropertyDescription("Evidence ids such as metric:name{labels}, log:123, deploy:0, alert:2, trace:<id>")
                        List<String> evidenceIds) {
    }

    public record RuledOut(@JsonPropertyDescription("The candidate cause") String candidate,
                           @JsonPropertyDescription("Why it is not the cause") String reason,
                           List<String> evidenceIds) {
    }

    public RcaReport withInvestigator(String name) {
        return new RcaReport(incidentId, category, component, summary, mechanism, onset, confidence, evidence, ruledOut,
                customerImpact, remediation, name);
    }

    public RcaReport withConfidence(Confidence c) {
        return new RcaReport(incidentId, category, component, summary, mechanism, onset, c, evidence, ruledOut, customerImpact,
                remediation, investigator);
    }

    public List<String> allEvidenceIds() {
        List<String> ids = new java.util.ArrayList<>();
        if (evidence != null) {
            evidence.forEach(c -> ids.addAll(c.evidenceIds() == null ? List.of() : c.evidenceIds()));
        }
        if (ruledOut != null) {
            ruledOut.forEach(r -> ids.addAll(r.evidenceIds() == null ? List.of() : r.evidenceIds()));
        }
        return ids;
    }
}
