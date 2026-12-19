package com.corebanking.transfer.application;

import com.corebanking.transfer.domain.ErrorCode;
import com.corebanking.transfer.domain.TransferStatus;
import com.corebanking.transfer.support.RequestContext;
import com.corebanking.transfer.support.UuidV7;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Drives one transfer through its states. Every state change is its own short transaction with its outbox event;
 * remote calls happen between transactions, never inside one.
 */
@Component
public class TransferProcessor {

    static final String TOPIC = "banking.transfer.events.v1";
    private static final Logger log = LoggerFactory.getLogger(TransferProcessor.class);

    private final TransferStore store;
    private final OutboxPort outbox;
    private final TransactionTemplate tx;
    private final Ports.Accounts accounts;
    private final Ports.Risk risk;
    private final Ports.Ledger ledger;
    private final Clock clock;
    private final MeterRegistry meters;
    private final TraceContext trace;

    public TransferProcessor(TransferStore store, OutboxPort outbox, TransactionTemplate tx, Ports.Accounts accounts,
                             Ports.Risk risk, Ports.Ledger ledger, Clock clock, MeterRegistry meters, TraceContext trace) {
        this.store = store;
        this.outbox = outbox;
        this.tx = tx;
        this.accounts = accounts;
        this.risk = risk;
        this.ledger = ledger;
        this.clock = clock;
        this.meters = meters;
        this.trace = trace;
    }

    /** Runs validation, risk and posting for a freshly REQUESTED transfer. */
    Transfer process(Transfer t, String customerToken) {
        // 1. accounts
        try {
            Optional<Ports.AccountState> debit = accounts.debitAccount(customerToken, t.debitAccountId());
            if (debit.isEmpty()) {
                return reject(t, ErrorCode.TRANSFER_DEBIT_ACCOUNT_NOT_FOUND);
            }
            if (!debit.get().debitsAllowed()) {
                return reject(t, ErrorCode.TRANSFER_DEBIT_ACCOUNT_NOT_ACTIVE);
            }
            Optional<Ports.AccountState> credit = accounts.creditAccount(t.creditAccountId());
            if (credit.isEmpty()) {
                return reject(t, ErrorCode.TRANSFER_CREDIT_ACCOUNT_NOT_FOUND);
            }
            if (!"ACTIVE".equals(credit.get().status())) {
                return reject(t, ErrorCode.TRANSFER_CREDIT_ACCOUNT_NOT_ACTIVE);
            }
            if (!t.currency().equals(debit.get().currency()) || !t.currency().equals(credit.get().currency())) {
                return reject(t, ErrorCode.TRANSFER_CURRENCY_MISMATCH);
            }
        } catch (Ports.DependencyUnavailable e) {
            log.warn("Account check unavailable transferId={} errorCode=TRANSFER_DEPENDENCY_UNAVAILABLE cause={}", t.transferId(), e.getMessage());
            return fail(t, TransferStatus.REQUESTED, ErrorCode.TRANSFER_DEPENDENCY_UNAVAILABLE);
        }
        t = move(t, TransferStatus.REQUESTED, TransferStatus.VALIDATED, TransferStore.Change.none());

        // 2. risk (fail closed)
        Ports.RiskDecision decision;
        try {
            decision = risk.assess(t.transferId(), t.debitAccountId(), t.creditAccountId(), t.amountMinor(), t.currency());
        } catch (Ports.DependencyUnavailable e) {
            log.warn("Risk unavailable transferId={} errorCode=TRANSFER_RISK_UNAVAILABLE cause={}", t.transferId(), e.getMessage());
            return fail(t, TransferStatus.VALIDATED, ErrorCode.TRANSFER_RISK_UNAVAILABLE);
        }
        String reasons = String.join(",", decision.reasonCodes());
        switch (decision.decision()) {
            case "APPROVE" -> t = move(t, TransferStatus.VALIDATED, TransferStatus.RISK_APPROVED,
                    new TransferStore.Change(null, "APPROVE", reasons, null, false, null));
            case "REVIEW" -> {
                count("in_review");
                return move(t, TransferStatus.VALIDATED, TransferStatus.IN_REVIEW,
                        new TransferStore.Change(null, "REVIEW", reasons, null, false, null));
            }
            default -> {
                return finishFailed(t, TransferStatus.VALIDATED, TransferStatus.REJECTED, ErrorCode.TRANSFER_RISK_REJECTED,
                        new TransferStore.Change(ErrorCode.TRANSFER_RISK_REJECTED.name(), "REJECT", reasons, null, false, null));
            }
        }

        // 3. ledger
        return post(t, TransferStatus.RISK_APPROVED);
    }

    /** Posts (or re-posts; postingKey = transferId makes it idempotent) and settles the outcome. */
    Transfer post(Transfer t, TransferStatus from) {
        Ports.PostingOutcome outcome = ledger.post(t.transferId(), t.debitAccountId(), t.creditAccountId(), t.amountMinor(), t.currency());
        return switch (outcome) {
            case Ports.PostingOutcome.Posted p -> complete(t, from, p.postingId());
            case Ports.PostingOutcome.Refused r -> {
                ErrorCode code = "INSUFFICIENT_FUNDS".equals(r.ledgerErrorCode())
                        ? ErrorCode.TRANSFER_INSUFFICIENT_FUNDS : ErrorCode.TRANSFER_POSTING_REJECTED;
                log.info("Ledger refused transferId={} ledgerErrorCode={}", t.transferId(), r.ledgerErrorCode());
                yield finishFailed(t, from, TransferStatus.REJECTED, code,
                        new TransferStore.Change(code.name(), null, null, null, true, null));
            }
            case Ports.PostingOutcome.Unknown u -> {
                log.warn("Posting outcome unknown transferId={} cause={} errorCode=TRANSFER_POSTING_UNKNOWN", t.transferId(), u.cause());
                if (from == TransferStatus.POSTING_UNKNOWN) {
                    tx.executeWithoutResult(s -> store.transition(t.transferId(), from, from,
                            new TransferStore.Change(null, null, null, null, true, null), "transfer-service", clock.instant()));
                    yield store.find(t.transferId()).orElseThrow();
                }
                count("posting_unknown");
                yield move(t, from, TransferStatus.POSTING_UNKNOWN, new TransferStore.Change(null, null, null, null, true, null));
            }
        };
    }

    private Transfer complete(Transfer t, TransferStatus from, java.util.UUID postingId) {
        Instant now = clock.instant();
        Transfer done = tx.execute(s -> {
            if (!store.transition(t.transferId(), from, TransferStatus.POSTED,
                    new TransferStore.Change(null, null, null, postingId, true, null), "transfer-service", now)) {
                return null;
            }
            store.transition(t.transferId(), TransferStatus.POSTED, TransferStatus.COMPLETED,
                    new TransferStore.Change(null, null, null, null, false, now), "transfer-service", now);
            Transfer u = store.find(t.transferId()).orElseThrow();
            outbox.append(envelope("TransferCompleted", u, now, new TransferEvents.TransferCompleted(t.transferId(),
                    t.debitAccountId(), t.creditAccountId(), new TransferEvents.Money(t.amountMinor(), t.currency()), postingId, now)),
                    TOPIC, t.transferId().toString());
            return u;
        });
        if (done == null) {
            return store.find(t.transferId()).orElseThrow(); // someone else settled it
        }
        count("completed");
        log.info("Transfer completed transferId={} postingId={} amountMinor={} currency={}", t.transferId(), postingId,
                t.amountMinor(), t.currency());
        return done;
    }

    private Transfer reject(Transfer t, ErrorCode code) {
        return finishFailed(t, TransferStatus.REQUESTED, TransferStatus.REJECTED, code,
                new TransferStore.Change(code.name(), null, null, null, false, null));
    }

    Transfer fail(Transfer t, TransferStatus from, ErrorCode code) {
        return finishFailed(t, from, TransferStatus.FAILED, code, new TransferStore.Change(code.name(), null, null, null, false, null));
    }

    private Transfer finishFailed(Transfer t, TransferStatus from, TransferStatus to, ErrorCode code, TransferStore.Change change) {
        Instant now = clock.instant();
        Transfer result = tx.execute(s -> {
            if (!store.transition(t.transferId(), from, to, change, "transfer-service", now)) {
                return null;
            }
            Transfer u = store.find(t.transferId()).orElseThrow();
            outbox.append(envelope("TransferFailed", u, now, new TransferEvents.TransferFailed(t.transferId(), code.name(), now, false)),
                    TOPIC, t.transferId().toString());
            return u;
        });
        if (result == null) {
            return store.find(t.transferId()).orElseThrow();
        }
        count(to == TransferStatus.REJECTED ? "rejected" : "failed");
        meters.counter("banking.transfer.failures", "failureCode", code.name()).increment();
        log.info("Transfer {} transferId={} failureCode={}", to.name().toLowerCase(), t.transferId(), code);
        return result;
    }

    private Transfer move(Transfer t, TransferStatus from, TransferStatus to, TransferStore.Change change) {
        Transfer r = tx.execute(s -> store.transition(t.transferId(), from, to, change, "transfer-service", clock.instant())
                ? store.find(t.transferId()).orElseThrow() : null);
        if (r == null) {
            throw new IllegalStateException("Transfer " + t.transferId() + " left " + from + " concurrently");
        }
        return r;
    }

    EventEnvelope<Object> envelope(String type, Transfer t, Instant now, Object payload) {
        return new EventEnvelope<>(UuidV7.next(clock), type, 1, "transfer-service", "Transfer", t.transferId(),
                t.version(), now, RequestContext.correlationId(), RequestContext.requestId(), trace.traceparent(), payload);
    }

    private void count(String outcome) {
        meters.counter("banking.transfer.outcomes", "outcome", outcome).increment();
    }
}
