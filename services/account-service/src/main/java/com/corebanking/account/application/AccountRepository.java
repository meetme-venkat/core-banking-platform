package com.corebanking.account.application;

import com.corebanking.account.domain.Account;
import com.corebanking.account.domain.AccountNumber;
import java.util.Optional;
import java.util.UUID;

/** Port: persistence of the account aggregate. */
public interface AccountRepository {

    Optional<Account> find(UUID id);

    /** Inserts or updates with optimistic locking; returns the stored aggregate with its new version. */
    Account save(Account account);

    boolean numberExists(AccountNumber number);
}
