package com.corebanking.transfer.domain;

/** Stable error codes of transfer-service (ADR-008). Also used as TransferFailed.failureCode. */
public enum ErrorCode {
    TRANSFER_NOT_FOUND(404, "Transfer not found"),
    TRANSFER_SAME_ACCOUNT(400, "Debit and credit account must differ"),
    TRANSFER_AMOUNT_INVALID(400, "Amount must be a positive integer in minor units"),
    TRANSFER_DEBIT_ACCOUNT_NOT_FOUND(422, "Debit account not found"),
    TRANSFER_CREDIT_ACCOUNT_NOT_FOUND(422, "Credit account not found"),
    TRANSFER_DEBIT_ACCOUNT_NOT_ACTIVE(422, "Debit account does not allow debits"),
    TRANSFER_CREDIT_ACCOUNT_NOT_ACTIVE(422, "Credit account is not active"),
    TRANSFER_CURRENCY_MISMATCH(422, "Account currency differs from the transfer currency"),
    TRANSFER_RISK_REJECTED(422, "Rejected by risk policy"),
    TRANSFER_INSUFFICIENT_FUNDS(422, "Insufficient funds"),
    TRANSFER_POSTING_REJECTED(422, "Ledger refused the posting"),
    TRANSFER_DEPENDENCY_UNAVAILABLE(503, "A required service is unavailable; nothing was posted"),
    TRANSFER_RISK_UNAVAILABLE(503, "Risk service unavailable; nothing was posted"),
    TRANSFER_INTERRUPTED(500, "Processing stopped before posting; nothing was posted"),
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
