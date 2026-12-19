package com.corebanking.rca.analysis;

import java.time.Instant;
import java.util.List;

/**
 * Something that changed during the window, found without any model.
 *
 * @param evidenceId the bundle evidence id it came from (a metric series or a log line)
 * @param kind       METRIC or LOG
 * @param subject    metric name, or "service|level|template" for logs
 * @param labels     metric labels, or the service for logs
 * @param baseline   typical value before the change (per 10 s bucket for logs)
 * @param peak       most extreme value after onset
 * @param onset      first time the change was seen
 * @param last       last time it was still seen
 * @param samples    up to three evidence ids showing it (log line ids; the series id for metrics)
 */
public record Anomaly(String evidenceId, Kind kind, String subject, String labels, double baseline, double peak,
                      Instant onset, Instant last, List<String> samples) {

    public enum Kind { METRIC, LOG }

    public boolean rising() {
        return peak > baseline;
    }

    public String label(String key) {
        for (String part : labels.split(",")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(key)) {
                return part.substring(eq + 1);
            }
        }
        return null;
    }

    public String describe() {
        return "%s %s{%s} %s from %s to %s at %s".formatted(kind, subject, labels, rising() ? "rose" : "fell",
                fmt(baseline), fmt(peak), onset);
    }

    private static String fmt(double v) {
        return Math.abs(v) >= 100 || v == Math.rint(v) ? String.valueOf(Math.round(v)) : String.format("%.3f", v);
    }
}
