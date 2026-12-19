package com.corebanking.account.application;

import com.corebanking.account.domain.Account;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;

/** What the API returns. The full account number appears only in the create response to its owner. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AccountView(UUID accountId, String accountNumber, String maskedAccountNumber, UUID partyId,
                          String accountType, String currency, String status, long version,
                          Instant createdAt, Instant updatedAt, Instant closedAt) {

    public static AccountView of(Account a, boolean revealNumber) {
        return new AccountView(a.id(), revealNumber ? a.number().reveal() : null, a.number().masked(), a.partyId(),
                a.type().name(), a.currency().getCurrencyCode(), a.status().name(), a.version(),
                a.createdAt(), a.updatedAt(), a.closedAt());
    }
}
