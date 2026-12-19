package com.corebanking.transfer.application;

import java.util.List;
import java.util.UUID;

/** Outbound ports. Adapters translate HTTP into these results; the service never sees HTTP. */
public final class Ports {

    private Ports() {
    }

    /** The dependency could not be reached or answered with a server error. For reads and risk this is safe to fail on. */
    public static class DependencyUnavailable extends RuntimeException {
        public DependencyUnavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public record AccountState(UUID accountId, String status, String currency, boolean debitsAllowed) {
    }

    public interface Accounts {
        /** Reads the debit account with the customer's own token, so account-service enforces ownership (404 if not theirs). */
        java.util.Optional<AccountState> debitAccount(String customerToken, UUID accountId);

        /** Reads the credit account's status with this service's token. */
        java.util.Optional<AccountState> creditAccount(UUID accountId);
    }

    public record RiskDecision(String decision, List<String> reasonCodes, String policyVersion) {
    }

    public interface Risk {
        RiskDecision assess(UUID transferId, UUID debitAccountId, UUID creditAccountId, long amountMinor, String currency);
    }

    public sealed interface PostingOutcome {
        record Posted(UUID postingId) implements PostingOutcome {
        }

        record Refused(String ledgerErrorCode) implements PostingOutcome {
        }

        /** Timeout, connection reset or 5xx: the posting may or may not exist. Never treat this as failed. */
        record Unknown(String cause) implements PostingOutcome {
        }
    }

    public interface Ledger {
        /** Idempotent: postingKey = transferId, so calling again after Unknown is safe. */
        PostingOutcome post(UUID transferId, UUID debitAccountId, UUID creditAccountId, long amountMinor, String currency);
    }
}
