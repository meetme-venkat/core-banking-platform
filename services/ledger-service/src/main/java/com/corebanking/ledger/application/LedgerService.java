package com.corebanking.ledger.application;

import com.corebanking.ledger.domain.AccountKind;
import com.corebanking.ledger.domain.DomainException;
import com.corebanking.ledger.domain.ErrorCode;
import com.corebanking.ledger.domain.Leg;
import com.corebanking.ledger.domain.PostingRules;
import com.corebanking.ledger.support.RequestContext;
import com.corebanking.ledger.support.UuidV7;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The ledger's use cases. A posting is one local transaction: lock the accounts, claim the postingKey, write the
 * legs, move the balances, append the event. Either all of it commits or none of it does.
 */
@Service
public class LedgerService {

    static final String TOPIC = "banking.ledger.events.v1";
    private static final Logger log = LoggerFactory.getLogger(LedgerService.class);
    private static final Pattern REASON = Pattern.compile("[A-Z][A-Z0-9_]{2,63}");

    private final LedgerStore store;
    private final OutboxPort outbox;
    private final Clock clock;
    private final MeterRegistry meters;
    private final TraceContext trace;

    public LedgerService(LedgerStore store, OutboxPort outbox, Clock clock, MeterRegistry meters, TraceContext trace) {
        this.store = store;
        this.outbox = outbox;
        this.clock = clock;
        this.meters = meters;
        this.trace = trace;
    }

    public record Result<T>(T value, boolean created) {
    }

    public record BalanceView(UUID accountId, String kind, String currency, long balanceMinor, long asOfPostingSequence) {
    }

    public record PostCommand(String postingKey, String currency, LocalDate valueDate, List<Leg> legs) {
    }

    @Transactional
    public Result<BalanceView> openAccount(UUID accountId, AccountKind kind, String currency) {
        RequestContext.operation("ledger.account.open");
        if (kind == null || currency == null || !currency.matches("[A-Z]{3}")) {
            throw new DomainException(ErrorCode.REQUEST_INVALID, "kind and an ISO 4217 currency are required");
        }
        boolean existed = store.findAccount(accountId).isPresent();
        LedgerStore.LedgerAccount a = store.openAccount(accountId, kind, currency, clock.instant());
        if (a.kind() != kind || !a.currency().equals(currency)) {
            throw new DomainException(ErrorCode.LEDGER_ACCOUNT_CONFLICT, "Ledger account exists as " + a.kind() + " " + a.currency());
        }
        return new Result<>(view(a), !existed);
    }

    @Transactional(readOnly = true)
    public BalanceView balance(UUID accountId) {
        RequestContext.operation("ledger.balance");
        return store.findAccount(accountId).map(LedgerService::view)
                .orElseThrow(() -> new DomainException(ErrorCode.LEDGER_ACCOUNT_NOT_FOUND, "No ledger account " + accountId));
    }

    @Transactional(readOnly = true)
    public PostingView posting(UUID postingId) {
        RequestContext.operation("ledger.posting.get");
        return store.findPosting(postingId).map(PostingView::of)
                .orElseThrow(() -> new DomainException(ErrorCode.POSTING_NOT_FOUND, "No posting " + postingId));
    }

    /** Lookup by postingKey: how a caller resolves a posting call whose outcome it never saw (ADR-004). */
    @Transactional(readOnly = true)
    public PostingView postingByKey(String postingKey) {
        RequestContext.operation("ledger.posting.lookup");
        return store.findPostingByKey(postingKey).map(PostingView::of)
                .orElseThrow(() -> new DomainException(ErrorCode.POSTING_NOT_FOUND, "No posting with that key"));
    }

    @Transactional
    public Result<PostingView> post(Caller caller, PostCommand cmd) {
        RequestContext.operation("ledger.post");
        try {
            PostingRules.validate(cmd.postingKey(), cmd.currency(), cmd.legs());
            LocalDate valueDate = cmd.valueDate() != null ? cmd.valueDate() : LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
            // the fingerprint uses the requested date, so a retry tomorrow of a dateless request still replays
            return record(caller, cmd.postingKey(), cmd.currency(), valueDate, cmd.valueDate(), cmd.legs(), null, null);
        } catch (DomainException e) {
            meters.counter("banking.ledger.postings", "outcome", "rejected", "errorCode", e.code().name()).increment();
            throw e;
        }
    }

    @Transactional
    public Result<PostingView> reverse(Caller caller, UUID postingId, String reversalKey, String reasonCode) {
        RequestContext.operation("ledger.reverse");
        try {
            if (reasonCode == null || !REASON.matcher(reasonCode).matches()) {
                throw new DomainException(ErrorCode.REQUEST_INVALID, "reasonCode must look like CUSTOMER_DISPUTE");
            }
            LedgerStore.Posting original = store.findPosting(postingId)
                    .orElseThrow(() -> new DomainException(ErrorCode.POSTING_NOT_FOUND, "No posting " + postingId));
            if (original.reversesPostingId() != null) {
                throw new DomainException(ErrorCode.POSTING_INVALID, "A reversal can't be reversed; post a new correction");
            }
            List<Leg> legs = original.legs().stream().map(Leg::reversed).toList();
            PostingRules.validate(reversalKey, original.currency(), legs);
            Optional<UUID> existing = store.findReversalOf(postingId);
            if (existing.isPresent() && store.findPostingByKey(reversalKey).map(p -> !p.postingId().equals(existing.get())).orElse(true)) {
                throw new DomainException(ErrorCode.POSTING_ALREADY_REVERSED, "Posting " + postingId + " was already reversed");
            }
            return record(caller, reversalKey, original.currency(), LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC),
                    null, legs, postingId, reasonCode);
        } catch (DomainException e) {
            meters.counter("banking.ledger.postings", "outcome", "rejected", "errorCode", e.code().name()).increment();
            throw e;
        }
    }

    private Result<PostingView> record(Caller caller, String key, String currency, LocalDate valueDate,
                                       LocalDate requestedValueDate, List<Leg> legs, UUID reverses, String reasonCode) {
        String fingerprint = fingerprint(currency, requestedValueDate, legs, reverses, reasonCode);
        Map<UUID, LedgerStore.LedgerAccount> accounts = store.lockAccounts(legs.stream().map(Leg::accountId).distinct().toList());

        Instant now = clock.instant();
        UUID postingId = UuidV7.next(clock);
        Optional<Long> sequence = store.insertPosting(new LedgerStore.NewPosting(postingId, key, currency, valueDate,
                fingerprint, reverses, reasonCode, caller.subject(), RequestContext.correlationId(), now));
        if (sequence.isEmpty()) {
            LedgerStore.Posting existing = store.findPostingByKey(key).orElseThrow();
            if (!existing.fingerprint().equals(fingerprint)) {
                throw new DomainException(ErrorCode.POSTING_KEY_REUSED, "postingKey " + key + " belongs to a different posting");
            }
            meters.counter("banking.ledger.postings", "outcome", "replayed", "errorCode", "none").increment();
            log.info("Posting replayed postingId={} postingKey={}", existing.postingId(), key);
            return new Result<>(PostingView.of(existing), false);
        }

        Map<UUID, Long> deltas = new HashMap<>();
        for (Leg leg : legs) {
            LedgerStore.LedgerAccount a = accounts.get(leg.accountId());
            if (a == null) {
                throw new DomainException(ErrorCode.LEDGER_ACCOUNT_NOT_FOUND, "No ledger account " + leg.accountId());
            }
            if (!a.currency().equals(leg.currency())) {
                throw new DomainException(ErrorCode.LEDGER_CURRENCY_MISMATCH, "Account " + a.accountId() + " is " + a.currency());
            }
            deltas.merge(leg.accountId(), leg.side().signed(leg.amountMinor()), Math::addExact);
        }
        for (Map.Entry<UUID, Long> d : deltas.entrySet()) {
            LedgerStore.LedgerAccount a = accounts.get(d.getKey());
            if (a.kind() == AccountKind.CUSTOMER && a.balanceMinor() + d.getValue() < 0) {
                throw new DomainException(ErrorCode.INSUFFICIENT_FUNDS, "Account " + a.accountId() + " has insufficient funds");
            }
        }

        long seq = sequence.get();
        store.insertLegs(postingId, legs);
        deltas.forEach((accountId, delta) -> store.applyBalance(accountId, delta, seq, now));

        LedgerStore.Posting saved = new LedgerStore.Posting(postingId, key, seq, currency, valueDate, fingerprint,
                reverses, reasonCode, now, legs);
        String partitionKey = (reverses != null ? reverses : postingId).toString();
        outbox.append(envelope("PostingRecorded", postingId, seq, now, new LedgerEvents.PostingRecorded(postingId, key, seq,
                currency, legs.stream().map(l -> new LedgerEvents.Entry(l.accountId(), l.side().name(),
                        new LedgerEvents.Money(l.amountMinor(), l.currency()))).toList(), valueDate)), TOPIC, partitionKey);
        if (reverses != null) {
            outbox.append(envelope("PostingReversed", postingId, seq, now,
                    new LedgerEvents.PostingReversed(postingId, reverses, reasonCode, seq)), TOPIC, partitionKey);
        }
        meters.counter("banking.ledger.postings", "outcome", "recorded", "errorCode", "none").increment();
        log.info("Posting recorded postingId={} postingKey={} sequence={} legs={} currency={}{}", postingId, key, seq,
                legs.size(), currency, reverses == null ? "" : " reverses=" + reverses);
        return new Result<>(PostingView.of(saved), true);
    }

    private EventEnvelope<Object> envelope(String type, UUID postingId, long seq, Instant now, Object payload) {
        return new EventEnvelope<>(UuidV7.next(clock), type, 1, "ledger-service", "Posting", postingId, seq, now,
                RequestContext.correlationId(), RequestContext.requestId(), trace.traceparent(), payload);
    }

    private static BalanceView view(LedgerStore.LedgerAccount a) {
        return new BalanceView(a.accountId(), a.kind().name(), a.currency(), a.balanceMinor(), a.lastPostingSequence());
    }

    static String fingerprint(String currency, LocalDate valueDate, List<Leg> legs, UUID reverses, String reason) {
        StringBuilder sb = new StringBuilder().append(currency).append('|').append(valueDate).append('|')
                .append(reverses).append('|').append(reason);
        for (Leg l : legs) {
            sb.append('|').append(l.accountId()).append(':').append(l.side()).append(':').append(l.amountMinor()).append(':').append(l.currency());
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
