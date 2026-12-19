package com.corebanking.account.domain;

/** Stable error codes of account-service. Never repurpose a code (ADR-008). */
public enum ErrorCode {
    ACCOUNT_NOT_FOUND(404, "Account not found"),
    ACCOUNT_STATE_TRANSITION_INVALID(409, "Account state transition not allowed"),
    ACCOUNT_CURRENCY_UNSUPPORTED(422, "Currency not supported"),
    ACCOUNT_PARTY_REFERENCE_INVALID(422, "partyId is not a valid external reference"),
    ACCOUNT_PARTY_MISMATCH(403, "partyId does not match the authenticated party"),
    ACCOUNT_NUMBER_COLLISION(503, "Could not allocate an account number, retry with the same Idempotency-Key"),
    ACCOUNT_CONCURRENT_MODIFICATION(409, "The account was changed by another request, retry"),
    IDEMPOTENCY_KEY_MISSING(400, "Idempotency-Key header is required"),
    IDEMPOTENCY_KEY_INVALID(400, "Idempotency-Key must be 1-64 characters [A-Za-z0-9-_.:]"),
    IDEMPOTENCY_KEY_REUSED(409, "Idempotency-Key was already used with a different request"),
    IDEMPOTENCY_REQUEST_IN_PROGRESS(409, "A request with this Idempotency-Key is still being processed"),
    REQUEST_INVALID(400, "Request is not valid"),
    ACCESS_DENIED(403, "Not allowed"),
    UNAUTHENTICATED(401, "Authentication required"),
    INTERNAL_ERROR(500, "Unexpected error");

    private final int httpStatus;
    private final String title;

    ErrorCode(int httpStatus, String title) {
        this.httpStatus = httpStatus;
        this.title = title;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String title() {
        return title;
    }
}
