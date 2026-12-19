package com.corebanking.rca.evidence;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One incident's evidence, loaded from a chaos-lab bundle (or an export with the same layout).
 * The investigator can only reach the files listed in the manifest; {@code sealed/} is refused outright.
 */
public final class Bundle {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record Incident(String id, Instant pagedAt, String source, String text, Instant windowStart, Instant windowEnd,
                           List<String> services) {
    }

    public record Point(Instant ts, double value) {
    }

    /** One labelled series of a fixed query. Its evidence id is {@code metric:<name>{labels}}. */
    public record Series(String metric, String labels, List<Point> points) {
        public String id() {
            return "metric:" + metric + "{" + labels + "}";
        }
    }

    /** Evidence id {@code log:<lineNo>} (1-based line in logs.jsonl). */
    public record LogLine(int lineNo, Instant ts, String service, String level, String logger, String errorCode,
                          String correlationId, String traceId, String message) {
        public String id() {
            return "log:" + lineNo;
        }
    }

    /** Evidence id {@code deploy:<index>}. */
    public record Deploy(int index, Instant ts, Instant finished, String service, String version, String author,
                         Map<String, String> configChanges, String note) {
        public String id() {
            return "deploy:" + index;
        }
    }

    /** Evidence id {@code alert:<index>}. */
    public record Alert(int index, String name, Map<String, String> labels, Instant firstSeen, Instant lastSeen) {
        public String id() {
            return "alert:" + index;
        }
    }

    public record TraceRef(String traceId, String root, String name, Instant start, Long durationMs) {
        public String id() {
            return "trace:" + traceId;
        }
    }

    private final Path root;
    private final Incident incident;
    private final Map<String, List<Series>> metrics;
    private final List<LogLine> logs;
    private final List<Deploy> deploys;
    private final List<Alert> alerts;
    private final List<TraceRef> traces;

    private Bundle(Path root) {
        this.root = root;
        this.incident = loadIncident();
        this.metrics = loadMetrics();
        this.logs = loadLogs();
        this.deploys = loadDeploys();
        this.alerts = loadAlerts();
        this.traces = loadTraces();
    }

    public static Bundle open(Path dir) {
        if (!Files.isRegularFile(dir.resolve("incident.json"))) {
            throw new IllegalArgumentException("Not an incident bundle: " + dir);
        }
        return new Bundle(dir.toAbsolutePath().normalize());
    }

    public Incident incident() { return incident; }
    public Map<String, List<Series>> metrics() { return metrics; }
    public List<LogLine> logs() { return logs; }
    public List<Deploy> deploys() { return deploys; }
    public List<Alert> alerts() { return alerts; }
    public List<TraceRef> traces() { return traces; }
    public Path root() { return root; }

    /** Reads a trace file. Spans are returned as raw JSON; the caller summarises them. */
    public JsonNode trace(String traceId) {
        if (!traceId.matches("[0-9a-f]{16,32}")) {
            throw new IllegalArgumentException("bad trace id");
        }
        return read("traces/" + traceId + ".json");
    }

    /** True if an evidence id names something that exists in this bundle. */
    public boolean exists(String evidenceId) {
        int colon = evidenceId.indexOf(':');
        if (colon < 0) {
            return false;
        }
        String kind = evidenceId.substring(0, colon);
        String ref = evidenceId.substring(colon + 1);
        try {
            return switch (kind) {
                case "metric" -> metrics.values().stream().flatMap(List::stream).anyMatch(s -> s.id().equals(evidenceId));
                case "log" -> { int n = Integer.parseInt(ref); yield n >= 1 && n <= logs.size(); }
                case "deploy" -> { int n = Integer.parseInt(ref); yield n >= 0 && n < deploys.size(); }
                case "alert" -> { int n = Integer.parseInt(ref); yield n >= 0 && n < alerts.size(); }
                case "trace" -> traces.stream().anyMatch(t -> t.traceId().equals(ref));
                default -> false;
            };
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // ---- loading ----

    private JsonNode read(String relative) {
        Path p = safe(relative);
        try {
            return JSON.readTree(Files.readString(p));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Every file access goes through here: no path escapes the bundle, nothing under sealed/ is readable. */
    Path safe(String relative) {
        Path p = root.resolve(relative).normalize();
        if (!p.startsWith(root) || root.relativize(p).startsWith("sealed")) {
            throw new SecurityException("Investigators may not read " + relative);
        }
        return p;
    }

    private Incident loadIncident() {
        JsonNode n = read("incident.json");
        List<String> services = new ArrayList<>();
        n.path("services").forEach(s -> services.add(s.asString()));
        return new Incident(n.path("id").asString(), Instant.parse(n.path("pagedAt").asString()), n.path("source").asString(),
                n.path("text").asString(), Instant.parse(n.path("window").path("start").asString()),
                Instant.parse(n.path("window").path("end").asString()), services);
    }

    private Map<String, List<Series>> loadMetrics() {
        Map<String, List<Series>> out = new LinkedHashMap<>();
        Path dir = safe("metrics");
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".csv")).sorted().toList()) {
                String name = f.getFileName().toString().replace(".csv", "");
                Map<String, List<Point>> byLabels = new LinkedHashMap<>();
                List<String> lines = Files.readAllLines(f);
                for (String line : lines.subList(Math.min(1, lines.size()), lines.size())) {
                    String[] parts = splitCsv(line);
                    if (parts.length < 3) {
                        continue;
                    }
                    double v;
                    try {
                        v = Double.parseDouble(parts[2]);
                    } catch (NumberFormatException e) {
                        continue; // NaN-like values from histogram_quantile with no data
                    }
                    if (Double.isNaN(v)) {
                        continue;
                    }
                    byLabels.computeIfAbsent(parts[1], k -> new ArrayList<>()).add(new Point(Instant.parse(parts[0]), v));
                }
                out.put(name, byLabels.entrySet().stream().map(e -> new Series(name, e.getKey(), e.getValue())).toList());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    private static String[] splitCsv(String line) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (char c : line.toCharArray()) {
            if (c == '"') {
                quoted = !quoted;
            } else if (c == ',' && !quoted) {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        parts.add(cur.toString());
        return parts.toArray(String[]::new);
    }

    private List<LogLine> loadLogs() {
        Path plain = safe("logs.jsonl");
        Path gz = safe("logs.jsonl.gz");
        if (!Files.isRegularFile(plain) && !Files.isRegularFile(gz)) {
            return List.of();
        }
        List<LogLine> out = new ArrayList<>();
        try (Stream<String> lines = Files.isRegularFile(plain) ? Files.lines(plain)
                : new java.io.BufferedReader(new java.io.InputStreamReader(new java.util.zip.GZIPInputStream(Files.newInputStream(gz)),
                java.nio.charset.StandardCharsets.UTF_8)).lines()) {
            int[] n = {0};
            lines.forEach(l -> {
                n[0]++;
                JsonNode j = JSON.readTree(l);
                String msg = j.path("message").asString("");
                out.add(new LogLine(n[0], Instant.parse(j.path("ts").asString()), j.path("service_name").asString(null),
                        j.path("level").asString(null), j.path("logger_name").asString(null), errorCode(j, msg),
                        j.path("correlationId").asString(null), j.path("traceId").asString(null), msg));
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    private static String errorCode(JsonNode j, String msg) {
        String fromField = j.path("errorCode").asString(null);
        if (fromField != null) {
            return fromField;
        }
        int i = msg.indexOf("errorCode=");
        if (i < 0) {
            return null;
        }
        int end = i + 10;
        while (end < msg.length() && (Character.isUpperCase(msg.charAt(end)) || msg.charAt(end) == '_' || Character.isDigit(msg.charAt(end)))) {
            end++;
        }
        return msg.substring(i + 10, end);
    }

    private List<Deploy> loadDeploys() {
        if (!Files.isRegularFile(safe("deploys.json"))) {
            return List.of();
        }
        List<Deploy> out = new ArrayList<>();
        JsonNode arr = read("deploys.json");
        for (int i = 0; i < arr.size(); i++) {
            JsonNode d = arr.get(i);
            Map<String, String> changes = new LinkedHashMap<>();
            d.path("config_diff").properties().forEach(e -> changes.put(e.getKey(), e.getValue().path("to").asString()));
            out.add(new Deploy(i, Instant.parse(d.path("ts").asString()), Instant.parse(d.path("finished").asString()),
                    d.path("service").asString(), d.path("version").asString(), d.path("author").asString(), changes,
                    d.path("note").asString("")));
        }
        out.sort(Comparator.comparing(Deploy::ts));
        return out;
    }

    private List<Alert> loadAlerts() {
        if (!Files.isRegularFile(safe("alerts.json"))) {
            return List.of();
        }
        List<Alert> out = new ArrayList<>();
        JsonNode arr = read("alerts.json");
        for (int i = 0; i < arr.size(); i++) {
            JsonNode a = arr.get(i);
            Map<String, String> labels = new LinkedHashMap<>();
            a.path("labels").properties().forEach(e -> labels.put(e.getKey(), e.getValue().asString()));
            out.add(new Alert(i, labels.getOrDefault("alertname", "?"), labels, Instant.parse(a.path("firstSeen").asString()),
                    Instant.parse(a.path("lastSeen").asString())));
        }
        return out;
    }

    private List<TraceRef> loadTraces() {
        if (!Files.isRegularFile(safe("traces/index.json"))) {
            return List.of();
        }
        List<TraceRef> out = new ArrayList<>();
        for (JsonNode t : read("traces/index.json")) {
            String start = t.path("start").asString(null);
            out.add(new TraceRef(t.path("traceId").asString(), t.path("root").asString(null), t.path("name").asString(null),
                    start == null ? null : Instant.parse(start), t.path("durationMs").isNumber() ? t.path("durationMs").asLong() : null));
        }
        return out;
    }
}
