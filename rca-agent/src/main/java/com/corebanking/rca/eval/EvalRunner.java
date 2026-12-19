package com.corebanking.rca.eval;

import com.corebanking.rca.evidence.Bundle;
import com.corebanking.rca.llm.LlmInvestigator;
import com.corebanking.rca.report.RcaReport;
import com.corebanking.rca.report.ReportWriter;
import com.corebanking.rca.rules.RulesInvestigator;
import com.corebanking.rca.validate.EvidenceValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Command line: {@code --bundles=<dir>} (every bundle under it) or {@code --bundle=<dir>}, {@code --mode=rules|llm|both},
 * {@code --out=<dir>}. Writes a report per bundle and, where sealed truth exists, a scoreboard.
 */
@Component
public class EvalRunner implements ApplicationRunner, ExitCodeGenerator {

    private static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    private final ObjectProvider<ChatClient.Builder> chat;
    private int exitCode;

    public EvalRunner(ObjectProvider<ChatClient.Builder> chat) {
        this.chat = chat;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        if (!args.containsOption("bundles") && !args.containsOption("bundle")) {
            System.out.println("usage: --bundles=<dir> | --bundle=<dir>  [--mode=rules|llm|both] [--out=target/rca]");
            return;
        }
        String mode = first(args, "mode", "rules");
        Path out = Path.of(first(args, "out", "target/rca"));
        List<Path> dirs = new ArrayList<>();
        if (args.containsOption("bundle")) {
            dirs.add(Path.of(first(args, "bundle", null)));
        } else {
            try (Stream<Path> s = Files.list(Path.of(first(args, "bundles", null)))) {
                s.filter(p -> Files.isRegularFile(p.resolve("incident.json"))).sorted().forEach(dirs::add);
            }
        }
        if ((mode.equals("llm") || mode.equals("both")) && System.getenv("OPENAI_API_KEY") == null) {
            System.err.println("OPENAI_API_KEY is not set; LLM mode needs it in the environment (never in a file).");
            exitCode = 2;
            return;
        }
        List<String> modes = mode.equals("both") ? List.of("rules", "llm") : List.of(mode);
        Map<String, List<Scorer.Score>> board = new LinkedHashMap<>();
        for (String m : modes) {
            LlmInvestigator llm = m.equals("llm") ? new LlmInvestigator(chat.getObject().build()) : null;
            for (Path dir : dirs) {
                Bundle bundle = Bundle.open(dir);
                RcaReport report;
                EvidenceValidator.Result validation;
                Map<String, Object> meta = new LinkedHashMap<>();
                long t0 = System.currentTimeMillis();
                if (llm == null) {
                    report = new RulesInvestigator().investigate(bundle);
                    validation = new EvidenceValidator().validate(report, bundle);
                    report = validation.report();
                } else {
                    LlmInvestigator.Outcome o = llm.investigate(bundle);
                    report = o.report();
                    validation = o.validation();
                    meta.put("fellBack", o.fellBack());
                    meta.put("toolCalls", o.toolCalls());
                    meta.put("modelViolations", o.modelViolations());
                }
                meta.put("millis", System.currentTimeMillis() - t0);
                Path dest = out.resolve(m).resolve(bundle.incident().id());
                Files.createDirectories(dest);
                Files.writeString(dest.resolve("report.json"), JSON.writeValueAsString(report));
                Files.writeString(dest.resolve("report.md"), ReportWriter.markdown(report));
                Files.writeString(dest.resolve("run.json"), JSON.writeValueAsString(Map.of("validation", validation.violations(), "meta", meta)));
                if (Files.isRegularFile(dir.resolve("sealed/truth.json"))) {
                    Scorer.Score s = new Scorer().score(Truth.load(dir), report, validation);
                    board.computeIfAbsent(m, k -> new ArrayList<>()).add(s);
                    System.out.printf("%-6s %-24s %s %3d  got %s%n", m, s.scenario(), s.pass() ? "PASS" : "FAIL", s.points(), s.got());
                } else {
                    System.out.printf("%-6s %-24s %s / %s -> %s%n", m, bundle.incident().id(), report.category(), report.component(), dest);
                }
            }
        }
        if (!board.isEmpty()) {
            Files.createDirectories(out);
            Files.writeString(out.resolve("scoreboard.md"), scoreboard(board));
            Files.writeString(out.resolve("scoreboard.json"), JSON.writeValueAsString(board));
            System.out.println("scoreboard: " + out.resolve("scoreboard.md"));
            if (args.containsOption("gate")) {
                int need = Integer.parseInt(first(args, "gate", "100"));
                for (var e : board.entrySet()) {
                    long passed = e.getValue().stream().filter(Scorer.Score::pass).count();
                    if (passed * 100 < (long) need * e.getValue().size()) {
                        exitCode = 1;
                    }
                }
            }
        }
    }

    static String scoreboard(Map<String, List<Scorer.Score>> board) {
        StringBuilder sb = new StringBuilder("# RCA scoreboard\n\n");
        board.forEach((mode, scores) -> {
            long pass = scores.stream().filter(Scorer.Score::pass).count();
            double avg = scores.stream().mapToInt(Scorer.Score::points).average().orElse(0);
            sb.append("## ").append(mode).append(": ").append(pass).append("/").append(scores.size()).append(" pass, average ")
                    .append(Math.round(avg)).append(" points\n\n")
                    .append("| Scenario | Expected | Got | Category | Component | Onset | Evidence | Red herring | Points | Result |\n")
                    .append("|---|---|---|---|---|---|---|---|---|---|\n");
            scores.forEach(s -> sb.append("| ").append(s.scenario()).append(" | ").append(s.expected()).append(" | ").append(s.got())
                    .append(" | ").append(ok(s.categoryOk())).append(" | ").append(ok(s.componentOk())).append(" | ").append(ok(s.onsetOk()))
                    .append(" | ").append(ok(s.evidenceOk())).append(" | ").append(s.redHerring() ? "blamed" : "no").append(" | ")
                    .append(s.points()).append(" | ").append(s.pass() ? "PASS" : "FAIL").append(" |\n"));
            sb.append('\n');
        });
        return sb.toString();
    }

    private static String ok(boolean b) {
        return b ? "yes" : "no";
    }

    private static String first(ApplicationArguments a, String name, String dflt) {
        List<String> v = a.getOptionValues(name);
        return v == null || v.isEmpty() ? dflt : v.getFirst();
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }
}
