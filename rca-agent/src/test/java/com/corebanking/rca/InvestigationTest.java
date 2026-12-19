package com.corebanking.rca;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.corebanking.rca.analysis.Anomaly;
import com.corebanking.rca.analysis.Detectors;
import com.corebanking.rca.eval.Scorer;
import com.corebanking.rca.eval.Truth;
import com.corebanking.rca.evidence.Bundle;
import com.corebanking.rca.report.RcaReport;
import com.corebanking.rca.report.RcaReport.Category;
import com.corebanking.rca.rules.RulesInvestigator;
import com.corebanking.rca.validate.EvidenceValidator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class InvestigationTest {

    @TempDir
    Path root;

    @Test
    void investigatorsCannotReadTheAnswerKey() throws Exception {
        Bundle b = Bundle.open(TestBundles.riskDown(root));
        assertThat(Files.exists(b.root().resolve("sealed/truth.json"))).isTrue();
        assertThatThrownBy(() -> b.trace("../sealed/truth")).isInstanceOf(IllegalArgumentException.class);
        assertThat(b.exists("log:1")).isTrue();
        assertThat(b.exists("log:999999")).isFalse();
        assertThat(b.exists("deploy:0")).isFalse();
        assertThat(b.exists("metric:circuit_breaker_state{name=fraud-risk-service,state=open}")).isTrue();
        assertThat(b.exists("metric:made_up{}")).isFalse();
    }

    @Test
    void healthyBaselineProducesNoSymptoms() {
        Bundle b = Bundle.open(TestBundles.clean(root));
        List<Anomaly> anomalies = Detectors.run(b);
        assertThat(anomalies).noneMatch(com.corebanking.rca.analysis.Signals::bad);
    }

    @Test
    void detectorsFindOnsetNearTheFault() {
        Bundle b = Bundle.open(TestBundles.riskDown(root));
        List<Anomaly> anomalies = Detectors.run(b);
        Anomaly breaker = anomalies.stream().filter(a -> a.evidenceId().contains("state=open")).findFirst().orElseThrow();
        assertThat(breaker.onset()).isEqualTo(TestBundles.t(80));
        assertThat(anomalies).anyMatch(a -> a.kind() == Anomaly.Kind.LOG && a.subject().contains("TRANSFER_RISK_UNAVAILABLE"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"risk-down", "kafka-down", "bad-deploy", "clean"})
    void rulesBaselinePassesEachCannedScenario(String name) {
        Path dir = build(name);
        Bundle b = Bundle.open(dir);
        RcaReport r = new RulesInvestigator().investigate(b);
        EvidenceValidator.Result v = new EvidenceValidator().validate(r, b);
        Scorer.Score s = new Scorer().score(Truth.load(dir), v.report(), v);
        assertThat(v.violations()).isEmpty();
        assertThat(s.pass()).as(s.toString()).isTrue();
    }

    @Test
    void badDeployBlamesTheLedgerChangeAndClearsTheRedHerring() {
        Bundle b = Bundle.open(TestBundles.badDeploy(root));
        RcaReport r = new RulesInvestigator().investigate(b);
        assertThat(r.category()).isEqualTo(Category.BAD_CHANGE);
        assertThat(r.component()).contains("ledger-service").contains("2.7.0").contains("LEDGER_DB_POOL=1");
        assertThat(r.ruledOut()).anyMatch(x -> x.candidate().contains("account-service") && x.evidenceIds().contains("deploy:0"));
        assertThat(r.confidence()).isEqualTo(RcaReport.Confidence.HIGH);
    }

    private Path build(String name) {
        Function<Path, Path> f = switch (name) {
            case "risk-down" -> TestBundles::riskDown;
            case "kafka-down" -> TestBundles::kafkaDown;
            case "bad-deploy" -> TestBundles::badDeploy;
            default -> TestBundles::clean;
        };
        return f.apply(root);
    }
}
