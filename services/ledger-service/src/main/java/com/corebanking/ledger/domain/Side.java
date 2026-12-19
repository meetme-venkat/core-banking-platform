package com.corebanking.ledger.domain;

public enum Side {
    DEBIT, CREDIT;

    public Side opposite() {
        return this == DEBIT ? CREDIT : DEBIT;
    }

    /** Signed effect on a balance kept as credits minus debits. */
    public long signed(long amountMinor) {
        return this == CREDIT ? amountMinor : -amountMinor;
    }
}
