package com.corebanking.account.application;

import com.corebanking.account.domain.DomainException;
import com.corebanking.account.domain.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs a state-changing operation at most once per (client, endpoint, key). The claim, the business change,
 * the outbox row and the stored response commit together, so a crash leaves either everything or nothing.
 */
@Component
public class Idempotency {

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private final IdempotencyStore store;
    private final JsonMapper json;

    public Idempotency(IdempotencyStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    public record Result<T>(T value, int httpStatus, boolean replayed) {
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public <T> Result<T> execute(String clientId, String endpoint, String key, Object request, int successStatus,
                                 Class<T> type, Supplier<T> operation) {
        if (key == null || key.isBlank()) {
            throw new DomainException(ErrorCode.IDEMPOTENCY_KEY_MISSING, "Send an Idempotency-Key header");
        }
        if (!KEY.matcher(key).matches()) {
            throw new DomainException(ErrorCode.IDEMPOTENCY_KEY_INVALID, "Invalid Idempotency-Key");
        }
        String scope = clientId + "|" + endpoint;
        String fingerprint = fingerprint(endpoint, request);
        if (!store.claim(scope, key, fingerprint)) {
            IdempotencyStore.Stored stored = store.find(scope, key).orElseThrow();
            if (!stored.fingerprint().equals(fingerprint)) {
                throw new DomainException(ErrorCode.IDEMPOTENCY_KEY_REUSED, "This key was used for a different request");
            }
            if (stored.state() == IdempotencyStore.State.IN_PROGRESS) {
                throw new DomainException(ErrorCode.IDEMPOTENCY_REQUEST_IN_PROGRESS, "Retry later with the same key");
            }
            return new Result<>(json.readValue(stored.responseBody(), type), stored.httpStatus(), true);
        }
        T value = operation.get();
        store.complete(scope, key, successStatus, json.writeValueAsString(value));
        return new Result<>(value, successStatus, false);
    }

    private String fingerprint(String endpoint, Object request) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(endpoint.getBytes(StandardCharsets.UTF_8));
            sha.update((byte) 0);
            sha.update(json.writeValueAsBytes(request));
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
