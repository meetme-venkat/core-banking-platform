package com.corebanking.ledger.application;

import com.corebanking.ledger.domain.AccountKind;
import com.corebanking.ledger.domain.Leg;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Persistence port of the ledger. Every method runs in the caller's transaction. */
public interface LedgerStore {

    record LedgerAccount(UUID accountId, AccountKind kind, String currency, long balanceMinor, long lastPostingSequence) {
    }

    record Posting(UUID postingId, String postingKey, long postingSequence, String currency, LocalDate valueDate,
                   String fingerprint, UUID reversesPostingId, String reasonCode, Instant createdAt, List<Leg> legs) {
    }

    record NewPosting(UUID postingId, String postingKey, String currency, LocalDate valueDate, String fingerprint,
                      UUID reversesPostingId, String reasonCode, String createdBy, String correlationId, Instant createdAt) {
    }

    /** Inserts the account unless it exists; returns the stored row either way. */
    LedgerAccount openAccount(UUID accountId, AccountKind kind, String currency, Instant now);

    Optional<LedgerAccount> findAccount(UUID accountId);

    /** Locks the accounts in id order (no deadlocks between postings) and returns those that exist. */
    Map<UUID, LedgerAccount> lockAccounts(Collection<UUID> accountIds);

    /** Inserts the posting header with the next sequence; empty if the postingKey is already taken. */
    Optional<Long> insertPosting(NewPosting posting);

    void insertLegs(UUID postingId, List<Leg> legs);

    void applyBalance(UUID accountId, long delta, long postingSequence, Instant now);

    Optional<Posting> findPosting(UUID postingId);

    Optional<Posting> findPostingByKey(String postingKey);

    Optional<UUID> findReversalOf(UUID postingId);
}
