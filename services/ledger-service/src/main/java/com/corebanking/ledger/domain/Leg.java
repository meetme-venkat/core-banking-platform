package com.corebanking.ledger.domain;

import java.util.UUID;

/** One entry of a posting. Amounts are positive integers in minor units (ADR-006). */
public record Leg(UUID accountId, Side side, long amountMinor, String currency) {

    public Leg reversed() {
        return new Leg(accountId, side.opposite(), amountMinor, currency);
    }
}
