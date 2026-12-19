package com.corebanking.transfer.application;

import com.corebanking.transfer.domain.DomainException;
import com.corebanking.transfer.domain.ErrorCode;
import com.corebanking.transfer.domain.TransferStatus;
import com.corebanking.transfer.support.RequestContext;
import com.corebanking.transfer.support.UuidV7;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TransferService {

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    private static final Pattern REFERENCE = Pattern.compile("[\\p{L}\\p{N} .,:/_-]{0,140}");

    private final TransferStore store;
    private final OutboxPort outbox;
    private final TransactionTemplate tx;
    private final TransferProcessor processor;
    private final Clock clock;

    public TransferService(TransferStore store, OutboxPort outbox, TransactionTemplate tx, TransferProcessor processor, Clock clock) {
        this.store = store;
        this.outbox = outbox;
        this.tx = tx;
        this.processor = processor;
        this.clock = clock;
    }

    public record Caller(String subject, String clientId, Optional<UUID> partyId, Set<String> scopes, String token) {
        boolean readsAll() {
            return scopes.contains("transfers:read-all");
        }
    }

    public record CreateCommand(UUID debitAccountId, UUID creditAccountId, long amountMinor, String currency, String reference) {
    }

    public record Result(TransferView view, int httpStatus, boolean replayed) {
    }

    public Result create(Caller caller, String idempotencyKey, CreateCommand cmd) {
        RequestContext.operation("transfer.create");
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new DomainException(ErrorCode.IDEMPOTENCY_KEY_MISSING, "Send an Idempotency-Key header");
        }
        if (!KEY.matcher(idempotencyKey).matches()) {
            throw new DomainException(ErrorCode.IDEMPOTENCY_KEY_INVALID, "Invalid Idempotency-Key");
        }
        if (cmd.debitAccountId().equals(cmd.creditAccountId())) {
            throw new DomainException(ErrorCode.TRANSFER_SAME_ACCOUNT, "Debit and credit account must differ");
        }
        if (cmd.amountMinor() <= 0) {
            throw new DomainException(ErrorCode.TRANSFER_AMOUNT_INVALID, "amountMinor must be positive");
        }
        if (cmd.reference() != null && !REFERENCE.matcher(cmd.reference()).matches()) {
            throw new DomainException(ErrorCode.REQUEST_INVALID, "reference: up to 140 letters, digits and . , : / _ -");
        }
        String fingerprint = fingerprint(cmd);
        Instant now = clock.instant();
        Transfer fresh = new Transfer(UuidV7.next(clock), caller.clientId(), idempotencyKey, fingerprint, caller.subject(),
                caller.partyId().orElse(null), cmd.debitAccountId(), cmd.creditAccountId(), cmd.amountMinor(), cmd.currency(),
                cmd.reference(), TransferStatus.REQUESTED, null, null, null, null, 0, now, now, null, 1);

        Boolean inserted = tx.execute(s -> {
            if (!store.insert(fresh)) {
                return false;
            }
            outbox.append(processor.envelope("TransferRequested", fresh, now, new TransferEvents.TransferRequested(fresh.transferId(),
                    fresh.debitAccountId(), fresh.creditAccountId(), new TransferEvents.Money(fresh.amountMinor(), fresh.currency()),
                    fresh.reference())), TransferProcessor.TOPIC, fresh.transferId().toString());
            return true;
        });
        if (!Boolean.TRUE.equals(inserted)) {
            Transfer existing = store.findByKey(caller.clientId(), idempotencyKey).orElseThrow();
            if (!existing.fingerprint().equals(fingerprint)) {
                throw new DomainException(ErrorCode.IDEMPOTENCY_KEY_REUSED, "This key was used for a different transfer");
            }
            if (existing.status().inFlight()) {
                throw new DomainException(ErrorCode.IDEMPOTENCY_REQUEST_IN_PROGRESS, "Retry later with the same key");
            }
            return new Result(TransferView.of(existing), 200, true);
        }
        Transfer done = processor.process(fresh, caller.token());
        return new Result(TransferView.of(done), statusFor(done.status()), false);
    }

    public TransferView get(Caller caller, UUID transferId) {
        RequestContext.operation("transfer.get");
        Transfer t = store.find(transferId).orElseThrow(() -> notFound(transferId));
        boolean own = caller.partyId().isPresent() && caller.partyId().get().equals(t.initiatorPartyId());
        if (!own && !caller.readsAll()) {
            throw notFound(transferId);
        }
        return TransferView.of(t);
    }

    static int statusFor(TransferStatus s) {
        return switch (s) {
            case IN_REVIEW, POSTING_UNKNOWN -> 202;
            default -> 201;
        };
    }

    private static DomainException notFound(UUID id) {
        return new DomainException(ErrorCode.TRANSFER_NOT_FOUND, "No transfer " + id);
    }

    private static String fingerprint(CreateCommand c) {
        String canonical = c.debitAccountId() + "|" + c.creditAccountId() + "|" + c.amountMinor() + "|" + c.currency() + "|" + c.reference();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
