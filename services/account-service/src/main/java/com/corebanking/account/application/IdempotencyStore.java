package com.corebanking.account.application;

import java.util.Optional;

/** Port: idempotency records (docs/architecture/01-integration-standards.md). */
public interface IdempotencyStore {

    enum State { IN_PROGRESS, COMPLETED }

    record Stored(String fingerprint, State state, int httpStatus, String responseBody) {
    }

    /** Inserts an IN_PROGRESS claim. Returns false if the key already exists (it then waits for a concurrent claim to commit). */
    boolean claim(String scope, String key, String fingerprint);

    Optional<Stored> find(String scope, String key);

    void complete(String scope, String key, int httpStatus, String responseBody);
}
