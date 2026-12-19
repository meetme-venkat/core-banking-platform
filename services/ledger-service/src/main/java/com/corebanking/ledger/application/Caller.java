package com.corebanking.ledger.application;

import java.util.Set;

/** Who is calling, from the validated JWT only. */
public record Caller(String subject, String clientId, Set<String> scopes) {

    public boolean has(String scope) {
        return scopes.contains(scope);
    }
}
