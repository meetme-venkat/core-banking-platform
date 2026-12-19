package com.corebanking.rca;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.corebanking.rca.eval.Scorer;
import com.corebanking.rca.eval.Truth;
import com.corebanking.rca.evidence.Bundle;
import com.corebanking.rca.rules.RulesInvestigator;
import com.corebanking.rca.validate.EvidenceValidator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Regression gate over the incidents recorded by the chaos lab (committed under chaos-lab/bundles). */
class RecordedIncidentsTest {

    private static final Path BUNDLES = Path.of("..", "chaos-lab", "bundles");

    @Test
    void rulesBaselineSolvesEveryRecordedIncident() throws Exception {
        assumeTrue(Files.isDirectory(BUNDLES), "no recorded bundles");
        List<Path> dirs;
        try (Stream<Path> s = Files.list(BUNDLES)) {
            dirs = s.filter(p -> Files.isRegularFile(p.resolve("sealed/truth.json"))).sorted().toList();
        }
        assumeTrue(!dirs.isEmpty(), "no recorded bundles");
        for (Path dir : dirs) {
            Bundle b = Bundle.open(dir);
            var report = new RulesInvestigator().investigate(b);
            var v = new EvidenceValidator().validate(report, b);
            Scorer.Score score = new Scorer().score(Truth.load(dir), v.report(), v);
            assertThat(score.pass()).as(score.toString()).isTrue();
        }
    }
}
