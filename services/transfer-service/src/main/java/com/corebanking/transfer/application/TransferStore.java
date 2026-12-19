package com.corebanking.transfer.application;

import com.corebanking.transfer.domain.TransferStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TransferStore {

    /** Inserts the transfer unless (clientId, idempotencyKey) is taken; false if taken. */
    boolean insert(Transfer t);

    Optional<Transfer> find(UUID transferId);

    Optional<Transfer> findByKey(String clientId, String idempotencyKey);

    record Change(String failureCode, String riskDecision, String riskReasons, UUID postingId, boolean countAttempt,
                  Instant completedAt) {
        public static Change none() {
            return new Change(null, null, null, null, false, null);
        }
    }

    /** Compare-and-set on status; records the transition in the state log. False if the row was not in {@code from}. */
    boolean transition(UUID transferId, TransferStatus from, TransferStatus to, Change change, String actor, Instant now);

    /** Transfers in {@code statuses} last updated before {@code olderThan}, oldest first, locked with SKIP LOCKED. */
    List<Transfer> lockStale(List<TransferStatus> statuses, Instant olderThan, int limit);
}
