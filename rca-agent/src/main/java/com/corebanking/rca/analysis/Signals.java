package com.corebanking.rca.analysis;

import com.corebanking.rca.evidence.Bundle;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Reads anomalies the way an on-call engineer would: which are symptoms, and which component each one points at. */
public final class Signals {

    /** Metric families where a fall is the bad direction. */
    private static final Set<String> BAD_WHEN_FALLING = Set.of("up", "db_pool_max");
    /** Families that only describe load, never a fault on their own. */
    private static final Set<String> CONTEXT_ONLY = Set.of("http_server_rate", "jvm_process_cpu", "db_pool_active");

    private Signals() {
    }

    /** True when the anomaly is a symptom (errors, latency, backlog, an open breaker, a service down). */
    public static boolean bad(Anomaly a) {
        if (a.kind() == Anomaly.Kind.LOG) {
            return true;
        }
        String m = a.subject();
        if (CONTEXT_ONLY.contains(m)) {
            return false;
        }
        if (m.equals("circuit_breaker_state")) {
            return "open".equals(a.label("state")) && a.rising() || "half_open".equals(a.label("state")) && a.rising();
        }
        if (m.equals("transfer_outcomes_rate")) {
            String o = a.label("outcome");
            return "completed".equals(o) ? !a.rising() : a.rising() && !"rejected".equals(o) && !"in_review".equals(o);
        }
        if (m.equals("http_client_errors_rate") && "CLIENT_ERROR".equals(a.label("outcome"))) {
            return false; // 4xx from a dependency is a business answer (refused, not found), not a fault
        }
        if (m.equals("transfer_failures_rate")) {
            String code = a.label("failureCode");
            return a.rising() && code != null && !code.equals("TRANSFER_INSUFFICIENT_FUNDS");
        }
        return BAD_WHEN_FALLING.contains(m) ? !a.rising() : a.rising();
    }

    /** The component an anomaly points at, or null. Toxiproxy aliases ("ledger-upstream") map back to the service. */
    public static String component(Anomaly a) {
        if (a.kind() == Anomaly.Kind.LOG) {
            String s = a.subject().toLowerCase(Locale.ROOT);
            if (s.contains("risk")) {
                return "fraud-risk-service";
            }
            if (s.contains("posting") || s.contains("ledger")) {
                return s.contains("topic") || s.contains("producer") ? "kafka" : "ledger-service";
            }
            if (s.contains("topic") || s.contains("producer") || s.contains("kafka") || s.contains("outbox publish")) {
                return "kafka";
            }
            if (s.contains("account")) {
                return "account-service";
            }
            return null;
        }
        return switch (a.subject()) {
            case "circuit_breaker_state" -> a.label("name");
            case "http_client_p99_seconds", "http_client_errors_rate" -> service(a.label("client_name"));
            case "transfer_failures_rate" -> fromCode(a.label("failureCode"));
            case "transfer_posting_unknown" -> "ledger-service";
            case "transfer_outcomes_rate" -> "posting_unknown".equals(a.label("outcome")) ? "ledger-service" : null;
            case "outbox_pending", "outbox_oldest_age_seconds" -> "kafka";
            default -> a.label("service");
        };
    }

    /** The service that reported the anomaly (where it was observed, not what it blames). */
    public static String observedIn(Anomaly a) {
        String s = a.label("service");
        return s != null ? s : a.subject().startsWith("transfer_") || a.subject().equals("circuit_breaker_state") ? "transfer-service" : null;
    }

    public static String service(String clientOrHost) {
        if (clientOrHost == null) {
            return null;
        }
        String h = clientOrHost.toLowerCase(Locale.ROOT);
        if (h.contains("risk")) {
            return "fraud-risk-service";
        }
        if (h.contains("ledger")) {
            return "ledger-service";
        }
        if (h.contains("account")) {
            return "account-service";
        }
        return h;
    }

    static String fromCode(String code) {
        if (code == null) {
            return null;
        }
        if (code.contains("RISK")) {
            return "fraud-risk-service";
        }
        if (code.contains("POSTING") || code.contains("LEDGER")) {
            return "ledger-service";
        }
        if (code.contains("ACCOUNT")) {
            return "account-service";
        }
        return null;
    }

    /** Approximate count of events from a per-second rate series between two times (10 s steps). */
    public static long integrate(Bundle bundle, String seriesId, Instant from, Instant to) {
        return Math.round(bundle.metrics().values().stream().flatMap(List::stream).filter(s -> s.id().equals(seriesId))
                .flatMap(s -> s.points().stream()).filter(p -> !p.ts().isBefore(from) && !p.ts().isAfter(to))
                .mapToDouble(p -> p.value() * 10).sum());
    }
}
