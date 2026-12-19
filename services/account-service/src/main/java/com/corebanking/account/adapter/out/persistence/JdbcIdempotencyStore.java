package com.corebanking.account.adapter.out.persistence;

import com.corebanking.account.application.IdempotencyStore;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class JdbcIdempotencyStore implements IdempotencyStore {

    private final JdbcClient jdbc;
    private final Clock clock;

    JdbcIdempotencyStore(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public boolean claim(String scope, String key, String fingerprint) {
        // ON CONFLICT DO NOTHING waits for a concurrent uncommitted claim on the same key, then sees its result.
        return jdbc.sql("""
                INSERT INTO account_idempotency (scope, idem_key, fingerprint, state, created_at)
                VALUES (:scope, :key, :fp, 'IN_PROGRESS', :now)
                ON CONFLICT (scope, idem_key) DO NOTHING""")
                .param("scope", scope).param("key", key).param("fp", fingerprint).param("now", now())
                .update() == 1;
    }

    @Override
    public Optional<Stored> find(String scope, String key) {
        return jdbc.sql("SELECT fingerprint, state, http_status, response_body FROM account_idempotency WHERE scope = :scope AND idem_key = :key")
                .param("scope", scope).param("key", key)
                .query((rs, i) -> new Stored(rs.getString(1), State.valueOf(rs.getString(2)), rs.getInt(3), rs.getString(4)))
                .optional();
    }

    @Override
    public void complete(String scope, String key, int httpStatus, String responseBody) {
        jdbc.sql("""
                UPDATE account_idempotency SET state = 'COMPLETED', http_status = :status, response_body = :body, completed_at = :now
                WHERE scope = :scope AND idem_key = :key""")
                .param("status", httpStatus).param("body", responseBody).param("now", now())
                .param("scope", scope).param("key", key).update();
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
