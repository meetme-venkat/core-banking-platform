package com.corebanking.account.adapter.out.persistence;

import com.corebanking.account.application.AuditPort;
import com.corebanking.account.domain.AccountStatus;
import com.corebanking.account.support.RequestContext;
import com.corebanking.account.support.UuidV7;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class JdbcAudit implements AuditPort {

    private final JdbcClient jdbc;
    private final Clock clock;

    JdbcAudit(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public void record(UUID accountId, String action, AccountStatus from, AccountStatus to, String actor, String reasonCode) {
        jdbc.sql("""
                INSERT INTO account_audit (id, account_id, action, from_status, to_status, actor, reason_code, correlation_id, occurred_at)
                VALUES (:id, :account, :action, :from, :to, :actor, :reason, :corr, :at)""")
                .param("id", UuidV7.next(clock)).param("account", accountId).param("action", action)
                .param("from", from == null ? null : from.name()).param("to", to.name()).param("actor", actor)
                .param("reason", reasonCode).param("corr", RequestContext.correlationId())
                .param("at", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)).update();
    }
}
