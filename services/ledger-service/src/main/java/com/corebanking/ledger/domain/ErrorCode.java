package com.corebanking.ledger.domain;

/** Stable error codes of ledger-service. Never repurpose a code (ADR-008). */
public enum ErrorCode {
    POSTING_NOT_FOUND(404, "Posting not found"),
    POSTING_UNBALANCED(422, "Debits must equal credits"),
    POSTING_INVALID(422, "Posting is not valid"),
    POSTING_KEY_REUSED(409, "postingKey was already used for a different posting"),
    POSTING_ALREADY_REVERSED(409, "Posting was already reversed"),
    LEDGER_ACCOUNT_NOT_FOUND(422, "Ledger account not found"),
    LEDGER_ACCOUNT_CONFLICT(409, "Ledger account exists with different attributes"),
    LEDGER_CURRENCY_MISMATCH(422, "Leg currency does not match the ledger account"),
    INSUFFICIENT_FUNDS(422, "Insufficient funds"),
    LEDGER_INVARIANT_VIOLATION(500, "Ledger invariant violation"),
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
