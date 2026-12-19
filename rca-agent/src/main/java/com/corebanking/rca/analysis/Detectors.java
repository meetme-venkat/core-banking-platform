package com.corebanking.rca.analysis;

import com.corebanking.rca.evidence.Bundle;
import com.corebanking.rca.evidence.Bundle.LogLine;
import com.corebanking.rca.evidence.Bundle.Point;
import com.corebanking.rca.evidence.Bundle.Series;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Deterministic change detection over a bundle. The baseline is the start of the window (before anything was
 * reported); a series or log template is anomalous when it moves well outside that baseline and stays there.
 * No knowledge of the scenarios is used: the thresholds are per metric family, not per incident.
 */
public final class Detectors {

    /** Smallest change that matters per metric family, so flat-zero baselines don't turn noise into findings. */
    private static final Map<String, Double> FLOOR = Map.ofEntries(
            Map.entry("up", 0.5),
            Map.entry("transfer_outcomes_rate", 2.0),
            Map.entry("transfer_failures_rate", 0.5),
            Map.entry("transfer_posting_unknown", 5.0),
            Map.entry("outbox_pending", 20.0),
            Map.entry("outbox_oldest_age_seconds", 10.0),
            Map.entry("ledger_invariant_violations", 0.5),
            Map.entry("circuit_breaker_state", 0.5),
            Map.entry("http_server_p99_seconds", 0.25),
            Map.entry("http_server_5xx_rate", 0.2),
            Map.entry("http_server_rate", 10.0),
            Map.entry("http_client_p99_seconds", 0.25),
            Map.entry("http_client_errors_rate", 0.5),
            Map.entry("db_pool_active", 3.0),
            Map.entry("db_pool_pending", 1.0),
            Map.entry("db_pool_max", 1.0),
            Map.entry("db_connection_timeouts_rate", 0.1),
            Map.entry("jvm_process_cpu", 0.3));

    private static final Pattern UUID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern QUOTED = Pattern.compile("'[^']*'|\"[^\"]*\"");
    private static final Pattern KV = Pattern.compile("=\\S+");
    private static final Pattern NUM = Pattern.compile("\\d+");
    private static final Duration BUCKET = Duration.ofSeconds(10);

    private Detectors() {
    }

    /** End of the baseline: the first 40 % of the time between window start and the page, at least 30 s. */
    public static Instant baselineEnd(Bundle.Incident incident) {
        Duration toPage = Duration.between(incident.windowStart(), incident.pagedAt());
        Duration base = toPage.multipliedBy(2).dividedBy(5);
        if (base.compareTo(Duration.ofSeconds(30)) < 0) {
            base = Duration.ofSeconds(30);
        }
        return incident.windowStart().plus(base);
    }

    public static List<Anomaly> run(Bundle bundle) {
        List<Anomaly> out = new ArrayList<>();
        Instant baseEnd = baselineEnd(bundle.incident());
        bundle.metrics().values().forEach(list -> list.forEach(s -> metric(s, baseEnd).ifPresent(out::add)));
        out.addAll(logs(bundle.logs(), bundle.incident().windowStart(), baseEnd, bundle.incident().windowEnd()));
        out.sort(Comparator.comparing(Anomaly::onset));
        return out;
    }

    static java.util.Optional<Anomaly> metric(Series s, Instant baseEnd) {
        List<Point> base = s.points().stream().filter(p -> p.ts().isBefore(baseEnd)).toList();
        List<Point> after = s.points().stream().filter(p -> !p.ts().isBefore(baseEnd)).toList();
        if (after.isEmpty()) {
            return java.util.Optional.empty();
        }
        double[] bv = base.stream().mapToDouble(Point::value).toArray();
        double median = bv.length == 0 ? 0 : median(bv);
        double mad = bv.length == 0 ? 0 : median(Arrays.stream(bv).map(v -> Math.abs(v - median)).toArray());
        double floor = FLOOR.getOrDefault(s.metric(), 0.5);
        double scale = Math.max(Math.max(1.4826 * mad * 4, Math.abs(median) * 0.5), floor);

        Instant onset = null;
        Instant last = null;
        double peak = median;
        int run = 0;
        for (int i = 0; i < after.size(); i++) {
            Point p = after.get(i);
            boolean off = Math.abs(p.value() - median) > scale;
            if (off) {
                run++;
                boolean lastPoint = i == after.size() - 1;
                if (onset == null && (run >= 2 || lastPoint && run >= 1)) {
                    onset = after.get(i - run + 1).ts();
                }
                last = p.ts();
                if (Math.abs(p.value() - median) > Math.abs(peak - median)) {
                    peak = p.value();
                }
            } else {
                run = 0;
            }
        }
        if (onset == null) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new Anomaly(s.id(), Anomaly.Kind.METRIC, s.metric(), s.labels(), median, peak, onset, last,
                List.of(s.id())));
    }

    /** Groups WARN and ERROR lines by service and message template and finds templates that burst after the baseline. */
    static List<Anomaly> logs(List<LogLine> lines, Instant windowStart, Instant baseEnd, Instant windowEnd) {
        Map<String, List<LogLine>> byKey = new LinkedHashMap<>();
        for (LogLine l : lines) {
            if (!"WARN".equals(l.level()) && !"ERROR".equals(l.level())) {
                continue;
            }
            byKey.computeIfAbsent(l.service() + "|" + l.level() + "|" + template(l), k -> new ArrayList<>()).add(l);
        }
        double baseBuckets = Math.max(1, Duration.between(windowStart, baseEnd).toSeconds() / (double) BUCKET.toSeconds());
        List<Anomaly> out = new ArrayList<>();
        byKey.forEach((key, list) -> {
            long baseCount = list.stream().filter(l -> l.ts().isBefore(baseEnd)).count();
            double basePerBucket = baseCount / baseBuckets;
            List<LogLine> after = list.stream().filter(l -> !l.ts().isBefore(baseEnd)).toList();
            if (after.size() < 3) {
                return;
            }
            // Bucket the post-baseline lines and find the first bucket that clearly exceeds the baseline rate.
            Map<Long, List<LogLine>> buckets = new LinkedHashMap<>();
            for (LogLine l : after) {
                buckets.computeIfAbsent(Duration.between(baseEnd, l.ts()).toSeconds() / BUCKET.toSeconds(), b -> new ArrayList<>()).add(l);
            }
            double threshold = Math.max(3, basePerBucket * 5 + 2);
            LogLine first = null;
            int peak = 0;
            LogLine lastLine = null;
            for (List<LogLine> b : buckets.values()) {
                if (b.size() >= threshold) {
                    if (first == null) {
                        first = b.getFirst();
                    }
                    lastLine = b.getLast();
                }
                peak = Math.max(peak, b.size());
            }
            if (first == null) {
                return;
            }
            String[] parts = key.split("\\|", 3);
            List<String> samples = after.stream().filter(l -> !l.ts().isBefore(after.getFirst().ts())).limit(3).map(LogLine::id).toList();
            out.add(new Anomaly(first.id(), Anomaly.Kind.LOG, parts[1] + " " + parts[2], "service=" + parts[0], basePerBucket, peak,
                    first.ts(), lastLine.ts(), samples));
        });
        return out;
    }

    /** Stable message shape: ids, numbers, quoted payloads and key values removed; first line only. */
    public static String template(LogLine l) {
        String m = l.message() == null ? "" : l.message().lines().findFirst().orElse("");
        m = QUOTED.matcher(m).replaceAll("*");
        m = UUID.matcher(m).replaceAll("*");
        m = KV.matcher(m).replaceAll("=*");
        m = NUM.matcher(m).replaceAll("#");
        String logger = l.logger() == null ? "" : l.logger().substring(l.logger().lastIndexOf('.') + 1);
        if (l.errorCode() != null) {
            m = m + " [" + l.errorCode() + "]";
        }
        return (logger + ": " + m).substring(0, Math.min(140, logger.length() + 2 + m.length()));
    }

    static double median(double[] v) {
        double[] s = v.clone();
        Arrays.sort(s);
        int n = s.length;
        return n % 2 == 1 ? s[n / 2] : (s[n / 2 - 1] + s[n / 2]) / 2;
    }
}
