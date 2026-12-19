package com.corebanking.account.application;

import com.corebanking.account.domain.AccountStatus;
import java.util.UUID;

/** Port: append-only audit of who changed an account, in the same transaction as the change. */
public interface AuditPort {

    void record(UUID accountId, String action, AccountStatus from, AccountStatus to, String actor, String reasonCode);
}
