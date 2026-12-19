package com.corebanking.rca;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * Builds small synthetic bundles for tests: 0..300 s window, page at 120 s, baseline until 48 s, 10 s steps.
 * Same file layout as the chaos lab writes, so tests never depend on a running stack.
 */
public final class TestBundles {

    public static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");

    private final Path dir;
    private final Map<String, List<String>> csv = new LinkedHashMap<>();
    private final List<String> logs = new ArrayList<>();
    private final List<String> deploys = new ArrayList<>();
    private final List<String> alerts = new ArrayList<>();
    private String pageText = "Customers report failing transfers.";
    private String truth;

    private TestBundles(Path dir) {
        this.dir = dir;
    }

    public static TestBundles at(Path dir) {
        return new TestBundles(dir);
    }

    public static Instant t(int seconds) {
        return T0.plusSeconds(seconds);
    }

    /** One series sampled every 10 s from 0 to 300 s. */
    public TestBundles series(String metric, String labels, IntFunction<Double> valueAtSecond) {
        List<String> rows = csv.computeIfAbsent(metric, k -> new ArrayList<>(List.of("timestamp,labels,value")));
        for (int s = 0; s <= 300; s += 10) {
            Double v = valueAtSecond.apply(s);
            if (v != null) {
                rows.add(t(s) + ",\"" + labels + "\"," + v);
            }
        }
        return this;
    }

    public TestBundles flat(String metric, String labels, double v) {
        return series(metric, labels, s -> v);
    }

    /** value {@code before} until {@code from}, then {@code during} until {@code to}, then back. */
    public TestBundles step(String metric, String labels, double before, double during, int from, int to) {
        return series(metric, labels, s -> s >= from && s < to ? during : before);
    }

    public TestBundles log(int second, String service, String level, String logger, String message) {
        logs.add("{\"ts\":\"%s\",\"service_name\":\"%s\",\"level\":\"%s\",\"logger_name\":\"%s\",\"message\":%s}".formatted(
                t(second).plusMillis(logs.size() % 1000), service, level, logger, quote(message)));
        return this;
    }

    public TestBundles logs(int from, int to, int every, String service, String level, String logger, String message) {
        for (int s = from; s < to; s += every) {
            log(s, service, level, logger, message);
        }
        return this;
    }

    public TestBundles deploy(int second, int seconds, String service, String version, String configKey, String configValue, String note) {
        String cfg = configKey == null ? "{}" : "{\"%s\":{\"to\":\"%s\"}}".formatted(configKey, configValue);
        deploys.add("{\"ts\":\"%s\",\"finished\":\"%s\",\"service\":\"%s\",\"version\":\"%s\",\"author\":\"ci-bot\",\"config_diff\":%s,\"note\":%s}"
                .formatted(t(second), t(second + seconds), service, version, cfg, quote(note)));
        return this;
    }

    public TestBundles alert(String name, String service, int first, int last) {
        alerts.add("{\"labels\":{\"alertname\":\"%s\",\"service\":\"%s\"},\"firstSeen\":\"%s\",\"lastSeen\":\"%s\"}"
                .formatted(name, service, t(first), t(last)));
        return this;
    }

    public TestBundles page(String text) {
        this.pageText = text;
        return this;
    }

    public TestBundles truth(String category, String component, int faultStart, String... notTheCause) {
        StringBuilder not = new StringBuilder();
        for (String n : notTheCause) {
            not.append(not.isEmpty() ? "" : ",").append(quote(n));
        }
        truth = "{\"scenario\":\"%s\",\"category\":\"%s\",\"component\":%s,\"fault\":{\"start\":\"%s\"},\"not_the_cause\":[%s]}"
                .formatted(dir.getFileName(), category, quote(component), t(faultStart), not);
        return this;
    }

    /** A healthy platform: every family present at a steady level. Scenarios add their faults on top. */
    public TestBundles healthy() {
        for (String svc : List.of("account-service", "ledger-service", "transfer-service")) {
            flat("up", "service=" + svc, 1);
            series("http_server_rate", "service=" + svc, s -> 30 + (s % 30) / 10.0);
            flat("outbox_pending", "service=" + svc, 5);
            flat("outbox_oldest_age_seconds", "service=" + svc, 0.5);
            flat("db_pool_max", "service=" + svc, 10);
            flat("db_pool_pending", "service=" + svc, 0);
            flat("db_connection_timeouts_rate", "service=" + svc, 0);
            flat("http_server_5xx_rate", "service=" + svc + ",uri=/api/v1/x", 0);
            series("http_server_p99_seconds", "service=" + svc + ",uri=/api/v1/x", s -> 0.05 + (s % 20) / 1000.0);
        }
        for (String dep : List.of("account-service", "ledger-service", "fraud-risk-service")) {
            flat("circuit_breaker_state", "name=" + dep + ",state=closed", 1);
            flat("circuit_breaker_state", "name=" + dep + ",state=open", 0);
        }
        series("transfer_outcomes_rate", "outcome=completed", s -> 28 + (s % 30) / 10.0);
        flat("transfer_outcomes_rate", "outcome=rejected", 0.6);
        flat("transfer_failures_rate", "failureCode=TRANSFER_INSUFFICIENT_FUNDS", 0.6);
        flat("transfer_posting_unknown", "", 0);
        flat("ledger_invariant_violations", "invariant=balance_matches_entries", 0);
        logs(0, 300, 7, "transfer-service", "INFO", "c.c.t.TransferProcessor", "Transfer completed transferId=x");
        logs(0, 300, 40, "transfer-service", "WARN", "c.c.t.TransferProcessor",
                "Transfer rejected transferId=x errorCode=TRANSFER_INSUFFICIENT_FUNDS");
        return this;
    }

    public Path write() {
        try {
            Files.createDirectories(dir.resolve("metrics"));
            Files.createDirectories(dir.resolve("traces"));
            Files.writeString(dir.resolve("incident.json"), """
                    {"id":"%s","pagedAt":"%s","source":"pager","text":%s,"window":{"start":"%s","end":"%s"},
                     "services":["account-service","ledger-service","transfer-service"]}""".formatted(dir.getFileName(), t(120),
                    quote(pageText), t(0), t(300)));
            for (var e : csv.entrySet()) {
                Files.write(dir.resolve("metrics").resolve(e.getKey() + ".csv"), e.getValue());
            }
            logs.sort(String::compareTo);
            Files.write(dir.resolve("logs.jsonl"), logs);
            Files.writeString(dir.resolve("deploys.json"), "[" + String.join(",", deploys) + "]");
            Files.writeString(dir.resolve("alerts.json"), "[" + String.join(",", alerts) + "]");
            Files.writeString(dir.resolve("traces/index.json"), "[]");
            if (truth != null) {
                Files.createDirectories(dir.resolve("sealed"));
                Files.writeString(dir.resolve("sealed/truth.json"), truth);
            }
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    // ---- canned scenarios ----

    public static Path riskDown(Path root) {
        return at(root.resolve("risk-down")).healthy()
                .step("circuit_breaker_state", "name=fraud-risk-service,state=open", 0, 1, 80, 200)
                .step("transfer_failures_rate", "failureCode=TRANSFER_RISK_UNAVAILABLE", 0, 40, 70, 200)
                .step("transfer_outcomes_rate", "outcome=failed", 0, 40, 70, 200)
                .step("http_client_errors_rate", "client_name=risk-upstream,outcome=SERVER_ERROR,service=transfer-service", 0, 40, 70, 200)
                .logs(70, 200, 1, "transfer-service", "WARN", "c.c.t.TransferProcessor",
                        "Risk unavailable transferId=abc errorCode=TRANSFER_RISK_UNAVAILABLE cause=fraud-risk-service unavailable")
                .truth("DEPENDENCY_DOWN", "fraud-risk-service (risk decisions)", 70).write();
    }

    public static Path kafkaDown(Path root) {
        return at(root.resolve("kafka-down")).healthy()
                .series("outbox_pending", "service=transfer-service", s -> s >= 70 ? 5.0 + (s - 70) * 50 : 5.0)
                .series("outbox_pending", "service=ledger-service", s -> s >= 70 ? 5.0 + (s - 70) * 30 : 5.0)
                .series("outbox_oldest_age_seconds", "service=transfer-service", s -> s >= 70 ? s - 70.0 : 0.5)
                .logs(75, 200, 5, "transfer-service", "WARN", "c.c.OutboxRelay",
                        "Outbox publish failed eventId=e1 topic=banking.transfer.events.v1 errorCode=OUTBOX_PUBLISH_FAILED")
                .truth("INFRASTRUCTURE_UNAVAILABLE", "kafka", 70).write();
    }

    /** Ledger deploy shrinks the pool at 80 s; an account-service deploy at 20 s is the red herring. */
    public static Path badDeploy(Path root) {
        return at(root.resolve("bad-deploy")).healthy()
                .deploy(20, 15, "account-service", "1.4.1", "FEATURE_STATEMENT_EXPORT", "true", "statement export flag")
                .deploy(80, 20, "ledger-service", "2.7.0", "LEDGER_DB_POOL", "1", "tune datasource")
                .step("db_pool_max", "service=ledger-service", 10, 1, 100, 400)
                .step("db_pool_pending", "service=ledger-service", 0, 12, 100, 400)
                .step("db_connection_timeouts_rate", "service=ledger-service", 0, 3, 100, 400)
                .step("http_server_5xx_rate", "service=ledger-service,uri=/api/v1/postings", 0, 3, 100, 400)
                .series("transfer_posting_unknown", "", s -> s >= 100 ? (s - 100) * 5.0 : 0.0)
                .logs(100, 300, 2, "transfer-service", "WARN", "c.c.t.TransferProcessor",
                        "Posting outcome unknown transferId=x cause=HttpServerErrorException errorCode=TRANSFER_POSTING_UNKNOWN")
                .page("Transfers slow; two deploys went out this morning.")
                .truth("BAD_CHANGE", "ledger-service deploy 2.7.0 (datasource pool size 1)", 80,
                        "account-service deploy 1.4.1 (feature flag only)", "kafka").write();
    }

    public static Path clean(Path root) {
        // a burst of 4xx answers from the ledger is business as usual (e.g. postings refused), not an incident
        return at(root.resolve("clean")).healthy()
                .step("http_client_errors_rate", "client_name=ledger-upstream,outcome=CLIENT_ERROR,service=transfer-service", 0.4, 1.2, 150, 180)
                .page("Customer says a transfer was slow.").truth("NO_INCIDENT", "none", 0).write();
    }
}
