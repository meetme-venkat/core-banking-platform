package com.corebanking.transfer.application;

import com.corebanking.transfer.domain.TransferStatus;
import java.time.Instant;
import java.util.UUID;

/** A transfer row as stored. */
public record Transfer(UUID transferId, String clientId, String idempotencyKey, String fingerprint, String initiator,
                       UUID initiatorPartyId, UUID debitAccountId, UUID creditAccountId, long amountMinor, String currency,
                       String reference, TransferStatus status, String failureCode, String riskDecision,
                       String riskReasons, UUID postingId, int postingAttempts, Instant createdAt, Instant updatedAt,
                       Instant completedAt, long version) {
}
