package com.corebanking.transfer.domain;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Transfer states (platform context). Money moves only from RISK_APPROVED. Before that state nothing can have been
 * posted, so a failure is FAILED or REJECTED; from RISK_APPROVED on, an unknown outcome is POSTING_UNKNOWN.
 */
public enum TransferStatus {
    REQUESTED, VALIDATED, RISK_APPROVED, POSTING_UNKNOWN, POSTED, COMPLETED, REJECTED, IN_REVIEW, FAILED;

    private static final Map<TransferStatus, Set<TransferStatus>> NEXT = Map.of(
            REQUESTED, EnumSet.of(VALIDATED, REJECTED, FAILED),
            VALIDATED, EnumSet.of(RISK_APPROVED, IN_REVIEW, REJECTED, FAILED),
            RISK_APPROVED, EnumSet.of(POSTED, POSTING_UNKNOWN, REJECTED, FAILED),
            POSTING_UNKNOWN, EnumSet.of(POSTED, REJECTED, FAILED),
            POSTED, EnumSet.of(COMPLETED),
            COMPLETED, EnumSet.noneOf(TransferStatus.class),
            REJECTED, EnumSet.noneOf(TransferStatus.class),
            IN_REVIEW, EnumSet.noneOf(TransferStatus.class),
            FAILED, EnumSet.noneOf(TransferStatus.class));

    public boolean canMoveTo(TransferStatus target) {
        return NEXT.get(this).contains(target);
    }

    public boolean terminal() {
        return NEXT.get(this).isEmpty();
    }

    /** States in which this service is still working on the request. */
    public boolean inFlight() {
        return this == REQUESTED || this == VALIDATED || this == RISK_APPROVED;
    }
}
