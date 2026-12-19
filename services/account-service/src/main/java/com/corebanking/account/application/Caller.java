package com.corebanking.account.application;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Who is calling, derived from the validated JWT only (never from headers or the body). */
public record Caller(String subject, String clientId, Optional<UUID> partyId, Set<String> scopes) {

    public boolean has(String scope) {
        return scopes.contains(scope);
    }

    public boolean isAdmin() {
        return has("accounts:admin");
    }

    public boolean owns(UUID accountParty) {
        return partyId.map(accountParty::equals).orElse(false);
    }
}
