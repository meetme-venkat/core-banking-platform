package com.corebanking.transfer.application;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;

/** Payloads matching contracts/schemas/transfer/*.v1.json. */
final class TransferEvents {

    private TransferEvents() {
    }

    record Money(long amountMinor, String currency) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TransferRequested(UUID transferId, UUID debitAccountId, UUID creditAccountId, Money amount, String reference) {
    }

    record TransferCompleted(UUID transferId, UUID debitAccountId, UUID creditAccountId, Money amount, UUID postingId,
                             Instant completedAt) {
    }

    record TransferFailed(UUID transferId, String failureCode, Instant failedAt, boolean posted) {
    }
}
