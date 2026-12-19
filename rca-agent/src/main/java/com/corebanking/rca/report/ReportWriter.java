package com.corebanking.rca.report;

import java.util.stream.Collectors;

/** Markdown for humans. The JSON next to it is the machine-readable copy. */
public final class ReportWriter {

    private ReportWriter() {
    }

    public static String markdown(RcaReport r) {
        StringBuilder sb = new StringBuilder();
        sb.append("# RCA: ").append(r.incidentId()).append("\n\n")
                .append("**Root cause:** ").append(r.category()).append(" in ").append(r.component()).append("  \n")
                .append("**Onset:** ").append(r.onset() == null ? "n/a" : r.onset()).append("  \n")
                .append("**Confidence:** ").append(r.confidence()).append("  \n")
                .append("**Investigator:** ").append(r.investigator()).append("\n\n")
                .append("## Summary\n\n").append(r.summary()).append("\n\n")
                .append("## What happened\n\n").append(r.mechanism()).append("\n\n")
                .append("## Customer impact\n\n").append(r.customerImpact()).append("\n\n")
                .append("## Evidence\n\n");
        if (r.evidence() != null) {
            r.evidence().forEach(c -> sb.append("- ").append(c.statement()).append(" (").append(ids(c.evidenceIds())).append(")\n"));
        }
        sb.append("\n## Ruled out\n\n");
        if (r.ruledOut() == null || r.ruledOut().isEmpty()) {
            sb.append("- nothing listed\n");
        } else {
            r.ruledOut().forEach(x -> sb.append("- **").append(x.candidate()).append("**: ").append(x.reason()).append(" (")
                    .append(ids(x.evidenceIds())).append(")\n"));
        }
        sb.append("\n## Next steps (for humans; the agent is read-only)\n\n");
        if (r.remediation() != null) {
            r.remediation().forEach(s -> sb.append("- ").append(s).append('\n'));
        }
        return sb.toString();
    }

    private static String ids(java.util.List<String> ids) {
        return ids == null ? "" : ids.stream().map(i -> "`" + i + "`").collect(Collectors.joining(", "));
    }
}
