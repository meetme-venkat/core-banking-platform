package com.corebanking.ledger.application;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PostingView(UUID postingId, String postingKey, long postingSequence, String currency, LocalDate valueDate,
                          List<LegView> legs, UUID reversesPostingId, String reasonCode, Instant createdAt) {

    public record LegView(UUID accountId, String side, long amountMinor, String currency) {
    }

    static PostingView of(LedgerStore.Posting p) {
        return new PostingView(p.postingId(), p.postingKey(), p.postingSequence(), p.currency(), p.valueDate(),
                p.legs().stream().map(l -> new LegView(l.accountId(), l.side().name(), l.amountMinor(), l.currency())).toList(),
                p.reversesPostingId(), p.reasonCode(), p.createdAt());
    }
}
