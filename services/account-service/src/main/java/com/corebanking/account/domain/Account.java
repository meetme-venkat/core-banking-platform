package com.corebanking.account.domain;

import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.UUID;

/**
 * The account aggregate. Plain Java: no Spring, no JPA. Every state change goes through
 * {@link #transitionTo}, which enforces the state machine.
 */
public final class Account {

    private final UUID id;
    private final AccountNumber number;
    private final UUID partyId;
    private final AccountType type;
    private final Currency currency;
    private AccountStatus status;
    private final long version;
    private final Instant createdAt;
    private Instant updatedAt;
    private Instant closedAt;

    public Account(UUID id, AccountNumber number, UUID partyId, AccountType type, Currency currency,
                   AccountStatus status, long version, Instant createdAt, Instant updatedAt, Instant closedAt) {
        this.id = Objects.requireNonNull(id);
        this.number = Objects.requireNonNull(number);
        this.partyId = Objects.requireNonNull(partyId);
        this.type = Objects.requireNonNull(type);
        this.currency = Objects.requireNonNull(currency);
        this.status = Objects.requireNonNull(status);
        this.version = version;
        this.createdAt = Objects.requireNonNull(createdAt);
        this.updatedAt = Objects.requireNonNull(updatedAt);
        this.closedAt = closedAt;
    }

    public static Account open(UUID id, AccountNumber number, UUID partyId, AccountType type, Currency currency, Instant now) {
        return new Account(id, number, partyId, type, currency, AccountStatus.PENDING_ACTIVATION, 0, now, now, null);
    }

    public AccountStatus activate(Instant now) {
        if (status != AccountStatus.PENDING_ACTIVATION) {
            throw invalid(AccountStatus.ACTIVE); // a blocked account comes back only through unblock
        }
        return transitionTo(AccountStatus.ACTIVE, now);
    }

    public AccountStatus block(Instant now) {
        return transitionTo(AccountStatus.BLOCKED, now);
    }

    public AccountStatus unblock(Instant now) {
        if (status != AccountStatus.BLOCKED) {
            throw invalid(AccountStatus.ACTIVE);
        }
        return transitionTo(AccountStatus.ACTIVE, now);
    }

    public AccountStatus close(Instant now) {
        AccountStatus from = transitionTo(AccountStatus.CLOSED, now);
        closedAt = now;
        return from;
    }

    /** Returns the previous status. */
    private AccountStatus transitionTo(AccountStatus target, Instant now) {
        if (!status.canMoveTo(target)) {
            throw invalid(target);
        }
        AccountStatus from = status;
        status = target;
        updatedAt = now;
        return from;
    }

    private DomainException invalid(AccountStatus target) {
        return new DomainException(ErrorCode.ACCOUNT_STATE_TRANSITION_INVALID, status + " -> " + target + " is not a valid transition");
    }

    public UUID id() { return id; }
    public AccountNumber number() { return number; }
    public UUID partyId() { return partyId; }
    public AccountType type() { return type; }
    public Currency currency() { return currency; }
    public AccountStatus status() { return status; }
    public long version() { return version; }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }
    public Instant closedAt() { return closedAt; }
}
