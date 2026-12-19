package com.corebanking.account.application;

import java.time.Instant;
import java.util.UUID;

/** Payloads of the account events, matching contracts/schemas/account/*.v1.json field for field. */
public final class AccountEvents {

    private AccountEvents() {
    }

    public record AccountCreated(UUID accountId, UUID partyId, String maskedAccountNumber, String accountType,
                                 String currency, String status) {
    }

    public record AccountActivated(UUID accountId, Instant activatedAt) {
    }

    public record AccountBlocked(UUID accountId, String reasonCode, Instant blockedAt) {
    }

    public record AccountUnblocked(UUID accountId, Instant unblockedAt) {
    }

    public record AccountClosed(UUID accountId, Instant closedAt, String reasonCode) {
    }
}
