package com.corebanking.ledger.application;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Payloads matching contracts/schemas/ledger/*.v1.json. */
final class LedgerEvents {

    private LedgerEvents() {
    }

    record Money(long amountMinor, String currency) {
    }

    record Entry(UUID accountId, String side, Money amount) {
    }

    record PostingRecorded(UUID postingId, String postingKey, long postingSequence, String currency,
                           List<Entry> entries, LocalDate valueDate) {
    }

    record PostingReversed(UUID postingId, UUID reversedPostingId, String reasonCode, long postingSequence) {
    }
}
