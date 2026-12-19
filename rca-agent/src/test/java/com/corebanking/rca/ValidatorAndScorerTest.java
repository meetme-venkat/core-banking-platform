package com.corebanking.rca;

import static org.assertj.core.api.Assertions.assertThat;

import com.corebanking.rca.eval.Scorer;
import com.corebanking.rca.eval.Truth;
import com.corebanking.rca.evidence.Bundle;
import com.corebanking.rca.report.RcaReport;
import com.corebanking.rca.report.RcaReport.Category;
import com.corebanking.rca.report.RcaReport.Claim;
import com.corebanking.rca.report.RcaReport.Confidence;
import com.corebanking.rca.validate.EvidenceValidator;
import com.corebanking.rca.validate.Pii;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ValidatorAndScorerTest {

    @TempDir
    Path root;

    private final EvidenceValidator validator = new EvidenceValidator();

    private static RcaReport report(String id, Category c, String component, String onset, Confidence conf, List<Claim> claims) {
        return new RcaReport(id, c, component, "summary", "mechanism", onset, conf, claims, List.of(), "impact", List.of("fix it"), "test");
    }

    @Test
    void inventedEvidenceIdsAreRejected() {
        Bundle b = Bundle.open(TestBundles.riskDown(root));
        var r = report("risk-down", Category.DEPENDENCY_DOWN, "fraud-risk-service", TestBundles.t(70).toString(), Confidence.MEDIUM,
                List.of(new Claim("breaker open", List.of("metric:circuit_breaker_state{name=fraud-risk-service,state=open}", "log:999999"))));
        var v = validator.validate(r, b);
        assertThat(v.valid()).isFalse();
        assertThat(v.violations()).anyMatch(s -> s.contains("log:999999"));
    }

    @Test
    void aDeployCannotBeBlamedForSymptomsThatCameBeforeIt() {
        Bundle b = Bundle.open(TestBundles.badDeploy(root));
        // blame the ledger deploy (starts at 80 s) for an onset at 40 s
        var r = report("bad-deploy", Category.BAD_CHANGE, "ledger-service deploy 2.7.0", TestBundles.t(40).toString(), Confidence.MEDIUM,
                List.of(new Claim("deploy", List.of("deploy:1"))));
        assertThat(validator.validate(r, b).violations()).anyMatch(s -> s.contains("after the onset"));
        // and a BAD_CHANGE must name the deploy it cites
        var r2 = report("bad-deploy", Category.BAD_CHANGE, "ledger-service", TestBundles.t(90).toString(), Confidence.MEDIUM,
                List.of(new Claim("deploy", List.of("deploy:1"))));
        assertThat(validator.validate(r2, b).violations()).anyMatch(s -> s.contains("must cite the blamed deploy"));
    }

    @Test
    void highConfidenceFromOneKindOfEvidenceIsDowngraded() {
        Bundle b = Bundle.open(TestBundles.riskDown(root));
        var r = report("risk-down", Category.DEPENDENCY_DOWN, "fraud-risk-service", TestBundles.t(70).toString(), Confidence.HIGH,
                List.of(new Claim("breaker open", List.of("metric:circuit_breaker_state{name=fraud-risk-service,state=open}"))));
        var v = validator.validate(r, b);
        assertThat(v.valid()).isTrue();
        assertThat(v.report().confidence()).isEqualTo(Confidence.MEDIUM);
    }

    @Test
    void customerDataAndClaimedActionsAreRejected() {
        Bundle b = Bundle.open(TestBundles.riskDown(root));
        List<Claim> ok = List.of(new Claim("x", List.of("log:1")));
        var pii = new RcaReport("risk-down", Category.DEPENDENCY_DOWN, "fraud-risk-service", "Customer jane@example.com lost money on 12345678",
                "m", TestBundles.t(70).toString(), Confidence.LOW, ok, List.of(), "i", List.of(), "t");
        assertThat(validator.validate(pii, b).violations()).anyMatch(s -> s.contains("customer-identifying"));
        var acted = new RcaReport("risk-down", Category.DEPENDENCY_DOWN, "fraud-risk-service", "We restarted the risk service.",
                "m", TestBundles.t(70).toString(), Confidence.LOW, ok, List.of(), "i", List.of(), "t");
        assertThat(validator.validate(acted, b).violations()).anyMatch(s -> s.contains("read-only"));
    }

    @Test
    void piiMaskingCoversTheUsualShapes() {
        assertThat(Pii.mask("holderName=\"Jane Doe\" email jane@x.io acct 12345678 iban GB82WEST12345698765432"))
                .doesNotContain("Jane").doesNotContain("jane@x.io").doesNotContain("12345678").doesNotContain("GB82WEST");
        assertThat(Pii.mask("transferId=01a28c6f-7d99-7d63-ac49-cddf17c98ae3")).contains("01a28c6f-7d99");
    }

    @Test
    void scorerCatchesTheRedHerringEvenWithTheRightCategory() {
        Path dir = TestBundles.badDeploy(root);
        Bundle b = Bundle.open(dir);
        var r = report("bad-deploy", Category.BAD_CHANGE, "account-service deploy 1.4.1", TestBundles.t(20).toString(), Confidence.MEDIUM,
                List.of(new Claim("deploy", List.of("deploy:0"))));
        var v = validator.validate(r, b);
        Scorer.Score s = new Scorer().score(Truth.load(dir), v.report(), v);
        assertThat(s.categoryOk()).isTrue();
        assertThat(s.redHerring()).isTrue();
        assertThat(s.pass()).isFalse();
    }

    @Test
    void wrongVersionOfTheRightServiceIsNotTheRightComponent() {
        Path dir = TestBundles.badDeploy(root);
        Bundle b = Bundle.open(dir);
        var r = report("bad-deploy", Category.BAD_CHANGE, "ledger-service deploy 2.6.9", TestBundles.t(90).toString(), Confidence.MEDIUM,
                List.of(new Claim("deploy", List.of("deploy:1"))));
        var v = validator.validate(r, b);
        assertThat(new Scorer().score(Truth.load(dir), v.report(), v).componentOk()).isFalse();
    }
}
