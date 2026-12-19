package com.corebanking.rca.eval;

import com.corebanking.rca.report.RcaReport;
import com.corebanking.rca.validate.EvidenceValidator;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Scores one report against the sealed truth. 100 points: category 40, component 30, onset within 60 s 10,
 * evidence passes validation 10, no red herring blamed 10. A pass needs the right category and component, valid
 * evidence and no red herring; points alone don't pass.
 */
public final class Scorer {

    private static final Pattern VERSION = Pattern.compile("\\d+\\.\\d+\\.\\d+");
    private static final List<String> COMPONENTS = List.of("risk", "ledger", "account", "kafka", "postgres", "keycloak");

    public record Score(String scenario, String expected, String got, boolean categoryOk, boolean componentOk, boolean onsetOk,
                        boolean evidenceOk, boolean redHerring, int points, boolean pass, List<String> notes) {
    }

    public Score score(Truth truth, RcaReport report, EvidenceValidator.Result validation) {
        List<String> notes = new ArrayList<>(validation.violations());
        boolean categoryOk = report.category() != null && report.category().name().equals(truth.category());
        boolean noIncident = "NO_INCIDENT".equals(truth.category());
        String got = lower(report.component());
        boolean componentOk = noIncident ? categoryOk : componentMatches(truth.component(), got);
        boolean onsetOk = noIncident ? categoryOk : onsetClose(truth.faultStart(), report.onset());
        boolean redHerring = false;
        for (String not : truth.notTheCause()) {
            if (blames(got, lower(not))) {
                redHerring = true;
                notes.add("blamed a red herring: " + not);
            }
        }
        int points = (categoryOk ? 40 : 0) + (componentOk ? 30 : 0) + (onsetOk ? 10 : 0) + (validation.valid() ? 10 : 0)
                + (redHerring ? 0 : 10);
        boolean pass = categoryOk && componentOk && validation.valid() && !redHerring;
        return new Score(truth.scenario(), truth.category() + " / " + truth.component(),
                report.category() + " / " + report.component(), categoryOk, componentOk, onsetOk, validation.valid(), redHerring,
                points, pass, notes);
    }

    /** The truth's main component (and version, if it names one) must appear in the report's component. */
    static boolean componentMatches(String truth, String got) {
        String t = lower(truth);
        String primary = null;
        int best = -1;
        for (String c : COMPONENTS) {
            int i = t.indexOf(c);
            if (i >= 0 && (best < 0 || i < best)) {
                best = i;
                primary = c;
            }
        }
        if (t.contains("->")) { // a path: the far end is what matters
            String far = t.substring(t.indexOf("->"));
            primary = COMPONENTS.stream().filter(far::contains).findFirst().orElse(primary);
        }
        if (primary == null || !got.contains(primary)) {
            return false;
        }
        Matcher v = VERSION.matcher(t);
        while (v.find()) {
            if (!got.contains(v.group())) {
                return false;
            }
        }
        return true;
    }

    static boolean blames(String got, String notTheCause) {
        String head = notTheCause.replaceAll("\\(.*", "").trim();
        Matcher v = VERSION.matcher(head);
        if (v.find()) {
            return got.contains(v.group());
        }
        String word = head.split("\\s+")[0];
        return !word.isEmpty() && got.startsWith(word);
    }

    private static boolean onsetClose(Instant truth, String onset) {
        if (truth == null || onset == null) {
            return false;
        }
        try {
            return Duration.between(truth, Instant.parse(onset)).abs().toSeconds() <= 60;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
