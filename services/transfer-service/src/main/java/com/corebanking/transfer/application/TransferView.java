package com.corebanking.transfer.application;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record TransferView(UUID transferId, String status, UUID debitAccountId, UUID creditAccountId, long amountMinor,
                           String currency, String reference, String failureCode, UUID postingId, Instant createdAt,
                           Instant completedAt) {

    static TransferView of(Transfer t) {
        return new TransferView(t.transferId(), t.status().name(), t.debitAccountId(), t.creditAccountId(), t.amountMinor(),
                t.currency(), t.reference(), t.failureCode(), t.postingId(), t.createdAt(), t.completedAt());
    }
}
