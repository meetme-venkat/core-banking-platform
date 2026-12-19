package com.corebanking.account.application;

import com.corebanking.account.domain.Account;
import com.corebanking.account.domain.AccountNumber;
import com.corebanking.account.domain.AccountStatus;
import com.corebanking.account.domain.AccountType;
import com.corebanking.account.domain.DomainException;
import com.corebanking.account.domain.ErrorCode;
import com.corebanking.account.support.RequestContext;
import com.corebanking.account.support.UuidV7;
import io.micrometer.core.instrument.MeterRegistry;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Account use cases. Each one is one local transaction: state change + audit + outbox (+ idempotency record). */
@Service
public class AccountService {

    static final String TOPIC = "banking.account.events.v1";
    private static final Logger log = LoggerFactory.getLogger(AccountService.class);
    private static final int NUMBER_ATTEMPTS = 5;

    private final AccountRepository accounts;
    private final OutboxPort outbox;
    private final AuditPort audit;
    private final Idempotency idempotency;
    private final Clock clock;
    private final MeterRegistry meters;
    private final TraceContext trace;
    private final Set<String> supportedCurrencies;
    private final SecureRandom random = new SecureRandom();

    public AccountService(AccountRepository accounts, OutboxPort outbox, AuditPort audit, Idempotency idempotency,
                          Clock clock, MeterRegistry meters, TraceContext trace,
                          @Value("${account.supported-currencies:GBP,EUR,USD,INR}") Set<String> supportedCurrencies) {
        this.accounts = accounts;
        this.outbox = outbox;
        this.audit = audit;
        this.idempotency = idempotency;
        this.clock = clock;
        this.meters = meters;
        this.trace = trace;
        this.supportedCurrencies = supportedCurrencies;
    }

    @Transactional
    public Idempotency.Result<AccountView> open(Caller caller, String idempotencyKey, OpenAccountCommand cmd) {
        RequestContext.operation("account.open");
        if (!caller.isAdmin() && !caller.owns(cmd.partyId())) {
            throw new DomainException(ErrorCode.ACCOUNT_PARTY_MISMATCH, "You can only open accounts for yourself");
        }
        AccountType type = parseType(cmd.accountType());
        Currency currency = parseCurrency(cmd.currency());
        return idempotency.execute(caller.clientId(), "POST /api/v1/accounts", idempotencyKey, cmd, 201, AccountView.class, () -> {
            Instant now = clock.instant();
            Account account = Account.open(UuidV7.next(clock), allocateNumber(), cmd.partyId(), type, currency, now);
            Account saved = accounts.save(account);
            audit.record(saved.id(), "OPEN", null, saved.status(), caller.subject(), null);
            publish(saved, "AccountCreated", new AccountEvents.AccountCreated(saved.id(), saved.partyId(),
                    saved.number().masked(), type.name(), currency.getCurrencyCode(), saved.status().name()));
            count("open", "ok");
            log.info("Account opened accountId={} number={} type={} currency={}", saved.id(), saved.number(), type, currency);
            return AccountView.of(saved, true);
        });
    }

    @Transactional(readOnly = true)
    public AccountView get(Caller caller, UUID id) {
        RequestContext.operation("account.get");
        Account a = load(id);
        if (!caller.isAdmin() && !caller.owns(a.partyId())) {
            throw notFound(id); // don't reveal that someone else's account exists
        }
        return AccountView.of(a, false);
    }

    public record StatusView(UUID accountId, String status, String currency, boolean debitsAllowed, long version) {
    }

    @Transactional(readOnly = true)
    public StatusView status(Caller caller, UUID id) {
        RequestContext.operation("account.status");
        Account a = load(id);
        if (!caller.has("accounts:read-status") && !caller.isAdmin() && !caller.owns(a.partyId())) {
            throw notFound(id);
        }
        return new StatusView(a.id(), a.status().name(), a.currency().getCurrencyCode(), a.status().allowsDebits(), a.version());
    }

    public record LifecycleCommand(UUID accountId, String action, String reasonCode) {
    }

    @Transactional
    public Idempotency.Result<AccountView> activate(Caller caller, String key, UUID id) {
        return lifecycle(caller, key, new LifecycleCommand(id, "activate", null), a -> {
            Instant now = clock.instant();
            AccountStatus from = a.activate(now);
            return new Change(from, "AccountActivated", new AccountEvents.AccountActivated(a.id(), now));
        });
    }

    @Transactional
    public Idempotency.Result<AccountView> block(Caller caller, String key, UUID id, String reasonCode) {
        return lifecycle(caller, key, new LifecycleCommand(id, "block", reasonCode), a -> {
            Instant now = clock.instant();
            AccountStatus from = a.block(now);
            return new Change(from, "AccountBlocked", new AccountEvents.AccountBlocked(a.id(), reasonCode, now));
        });
    }

    @Transactional
    public Idempotency.Result<AccountView> unblock(Caller caller, String key, UUID id) {
        return lifecycle(caller, key, new LifecycleCommand(id, "unblock", null), a -> {
            Instant now = clock.instant();
            AccountStatus from = a.unblock(now);
            return new Change(from, "AccountUnblocked", new AccountEvents.AccountUnblocked(a.id(), now));
        });
    }

    @Transactional
    public Idempotency.Result<AccountView> close(Caller caller, String key, UUID id, String reasonCode) {
        return lifecycle(caller, key, new LifecycleCommand(id, "close", reasonCode), a -> {
            Instant now = clock.instant();
            AccountStatus from = a.close(now);
            return new Change(from, "AccountClosed", new AccountEvents.AccountClosed(a.id(), now, reasonCode));
        });
    }

    private record Change(AccountStatus from, String eventType, Object payload) {
    }

    private Idempotency.Result<AccountView> lifecycle(Caller caller, String key, LifecycleCommand cmd,
                                                      java.util.function.Function<Account, Change> transition) {
        RequestContext.operation("account." + cmd.action());
        return idempotency.execute(caller.clientId(), "POST /api/v1/accounts/{id}/" + cmd.action(), key, cmd, 200,
                AccountView.class, () -> {
                    Account a = load(cmd.accountId());
                    Change change;
                    try {
                        change = transition.apply(a);
                    } catch (DomainException e) {
                        count(cmd.action(), "rejected");
                        throw e;
                    }
                    Account saved = accounts.save(a);
                    audit.record(saved.id(), cmd.action().toUpperCase(), change.from(), saved.status(), caller.subject(), cmd.reasonCode());
                    publish(saved, change.eventType(), change.payload());
                    count(cmd.action(), "ok");
                    log.info("Account {} accountId={} {} -> {}", cmd.action(), saved.id(), change.from(), saved.status());
                    return AccountView.of(saved, false);
                });
    }

    private void publish(Account saved, String eventType, Object payload) {
        outbox.append(new EventEnvelope<>(UuidV7.next(clock), eventType, 1, "account-service", "Account", saved.id(),
                saved.version() + 1, clock.instant(), RequestContext.correlationId(), RequestContext.requestId(),
                trace.traceparent(), payload), TOPIC, saved.id().toString());
    }

    private AccountNumber allocateNumber() {
        for (int i = 0; i < NUMBER_ATTEMPTS; i++) {
            AccountNumber candidate = AccountNumber.generate(random);
            if (!accounts.numberExists(candidate)) {
                return candidate; // the unique constraint still guards a concurrent duplicate at commit
            }
        }
        throw new DomainException(ErrorCode.ACCOUNT_NUMBER_COLLISION, "No free account number after " + NUMBER_ATTEMPTS + " attempts");
    }

    private Account load(UUID id) {
        return accounts.find(id).orElseThrow(() -> notFound(id));
    }

    private static DomainException notFound(UUID id) {
        return new DomainException(ErrorCode.ACCOUNT_NOT_FOUND, "No account " + id);
    }

    private static AccountType parseType(String value) {
        try {
            return AccountType.valueOf(value);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new DomainException(ErrorCode.REQUEST_INVALID, "accountType must be CURRENT or SAVINGS");
        }
    }

    private Currency parseCurrency(String code) {
        if (code == null || !supportedCurrencies.contains(code)) {
            throw new DomainException(ErrorCode.ACCOUNT_CURRENCY_UNSUPPORTED, "Supported currencies: " + supportedCurrencies);
        }
        return Currency.getInstance(code);
    }

    private void count(String action, String outcome) {
        meters.counter("banking.account.lifecycle", "action", action, "outcome", outcome).increment();
    }

    /** Reads the current trace context for the event envelope. */
    public interface TraceContext {
        String traceparent();
    }

}
