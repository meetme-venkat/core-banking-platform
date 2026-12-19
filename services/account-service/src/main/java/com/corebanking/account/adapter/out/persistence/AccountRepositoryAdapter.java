package com.corebanking.account.adapter.out.persistence;

import com.corebanking.account.application.AccountRepository;
import com.corebanking.account.domain.Account;
import com.corebanking.account.domain.AccountNumber;
import com.corebanking.account.domain.AccountStatus;
import com.corebanking.account.domain.AccountType;
import com.corebanking.account.domain.DomainException;
import com.corebanking.account.domain.ErrorCode;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

@Component
class AccountRepositoryAdapter implements AccountRepository {

    private final AccountJpaRepository jpa;

    AccountRepositoryAdapter(AccountJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public Optional<Account> find(UUID id) {
        return jpa.findById(id).map(AccountRepositoryAdapter::toDomain);
    }

    @Override
    public Account save(Account account) {
        AccountEntity e = jpa.findById(account.id()).orElseGet(AccountEntity::new);
        boolean isNew = e.id == null;
        if (!isNew && e.version != account.version()) {
            throw new DomainException(ErrorCode.ACCOUNT_CONCURRENT_MODIFICATION, "Account changed concurrently");
        }
        if (isNew) {
            e.id = account.id();
            e.accountNumber = account.number().reveal();
            e.partyId = account.partyId();
            e.accountType = account.type().name();
            e.currency = account.currency().getCurrencyCode();
            e.createdAt = account.createdAt();
        }
        e.status = account.status().name();
        e.updatedAt = account.updatedAt();
        e.closedAt = account.closedAt();
        try {
            return toDomain(jpa.saveAndFlush(e));
        } catch (ObjectOptimisticLockingFailureException ex) {
            throw new DomainException(ErrorCode.ACCOUNT_CONCURRENT_MODIFICATION, "Account changed concurrently");
        }
    }

    @Override
    public boolean numberExists(AccountNumber number) {
        return jpa.existsByAccountNumber(number.reveal());
    }

    private static Account toDomain(AccountEntity e) {
        return new Account(e.id, AccountNumber.of(e.accountNumber), e.partyId, AccountType.valueOf(e.accountType),
                Currency.getInstance(e.currency), AccountStatus.valueOf(e.status), e.version, e.createdAt, e.updatedAt, e.closedAt);
    }
}
