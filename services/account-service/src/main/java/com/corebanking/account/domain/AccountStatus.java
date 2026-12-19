package com.corebanking.account.domain;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** Account states and the only transitions allowed between them (Prompt 01 §6). */
public enum AccountStatus {
    PENDING_ACTIVATION, ACTIVE, BLOCKED, CLOSED;

    private static final Map<AccountStatus, Set<AccountStatus>> ALLOWED = Map.of(
            PENDING_ACTIVATION, EnumSet.of(ACTIVE),
            ACTIVE, EnumSet.of(BLOCKED, CLOSED),
            BLOCKED, EnumSet.of(ACTIVE, CLOSED),
            CLOSED, EnumSet.noneOf(AccountStatus.class));

    public boolean canMoveTo(AccountStatus target) {
        return ALLOWED.get(this).contains(target);
    }

    /** Blocked and closed accounts can't start debit-capable operations. */
    public boolean allowsDebits() {
        return this == ACTIVE;
    }
}
