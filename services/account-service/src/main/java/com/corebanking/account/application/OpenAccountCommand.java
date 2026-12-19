package com.corebanking.account.application;

import java.util.UUID;

public record OpenAccountCommand(UUID partyId, String accountType, String currency) {
}
