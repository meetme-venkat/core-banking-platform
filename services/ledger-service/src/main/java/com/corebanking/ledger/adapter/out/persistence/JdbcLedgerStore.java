package com.corebanking.ledger.adapter.out.persistence;

import com.corebanking.ledger.application.LedgerStore;
import com.corebanking.ledger.domain.AccountKind;
import com.corebanking.ledger.domain.Leg;
import com.corebanking.ledger.domain.Side;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional(propagation = Propagation.MANDATORY)
class JdbcLedgerStore implements LedgerStore {

    private static final String POSTING_COLUMNS = """
            posting_id, posting_key, posting_sequence, currency, value_date, fingerprint, reverses_posting_id,
            reason_code, created_at""";

    private final JdbcClient jdbc;

    JdbcLedgerStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static OffsetDateTime utc(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static LedgerAccount account(ResultSet rs, int i) throws SQLException {
        return new LedgerAccount(rs.getObject("account_id", UUID.class), AccountKind.valueOf(rs.getString("kind")),
                rs.getString("currency"), rs.getLong("balance_minor"), rs.getLong("last_posting_sequence"));
    }

    @Override
    public LedgerAccount openAccount(UUID accountId, AccountKind kind, String currency, Instant now) {
        jdbc.sql("""
                INSERT INTO ledger_accounts (account_id, kind, currency, created_at, updated_at)
                VALUES (:id, :kind, :ccy, :now, :now) ON CONFLICT (account_id) DO NOTHING""")
                .param("id", accountId).param("kind", kind.name()).param("ccy", currency).param("now", utc(now)).update();
        return findAccount(accountId).orElseThrow();
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public Optional<LedgerAccount> findAccount(UUID accountId) {
        return jdbc.sql("SELECT * FROM ledger_accounts WHERE account_id = :id").param("id", accountId)
                .query(JdbcLedgerStore::account).optional();
    }

    @Override
    public Map<UUID, LedgerAccount> lockAccounts(Collection<UUID> accountIds) {
        Map<UUID, LedgerAccount> out = new LinkedHashMap<>();
        jdbc.sql("SELECT * FROM ledger_accounts WHERE account_id IN (:ids) ORDER BY account_id FOR UPDATE")
                .param("ids", accountIds).query(JdbcLedgerStore::account).list()
                .forEach(a -> out.put(a.accountId(), a));
        return out;
    }

    @Override
    public Optional<Long> insertPosting(NewPosting p) {
        return jdbc.sql("""
                INSERT INTO postings (posting_id, posting_key, posting_sequence, currency, value_date, fingerprint,
                                      reverses_posting_id, reason_code, created_by, correlation_id, created_at)
                VALUES (:id, :key, nextval('posting_sequence'), :ccy, :vd, :fp, :rev, :reason, :by, :cid, :at)
                ON CONFLICT (posting_key) DO NOTHING
                RETURNING posting_sequence""")
                .param("id", p.postingId()).param("key", p.postingKey()).param("ccy", p.currency())
                .param("vd", p.valueDate()).param("fp", p.fingerprint()).param("rev", p.reversesPostingId())
                .param("reason", p.reasonCode()).param("by", p.createdBy()).param("cid", p.correlationId())
                .param("at", utc(p.createdAt()))
                .query(Long.class).optional();
    }

    @Override
    public void insertLegs(UUID postingId, List<Leg> legs) {
        for (int i = 0; i < legs.size(); i++) {
            Leg l = legs.get(i);
            jdbc.sql("""
                    INSERT INTO ledger_entries (posting_id, leg_no, account_id, side, amount_minor, currency)
                    VALUES (:p, :n, :a, :s, :amt, :ccy)""")
                    .param("p", postingId).param("n", i + 1).param("a", l.accountId()).param("s", l.side().name())
                    .param("amt", l.amountMinor()).param("ccy", l.currency()).update();
        }
    }

    @Override
    public void applyBalance(UUID accountId, long delta, long postingSequence, Instant now) {
        jdbc.sql("""
                UPDATE ledger_accounts SET balance_minor = balance_minor + :d,
                       last_posting_sequence = GREATEST(last_posting_sequence, :seq), updated_at = :now
                WHERE account_id = :id""")
                .param("d", delta).param("seq", postingSequence).param("now", utc(now)).param("id", accountId).update();
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public Optional<Posting> findPosting(UUID postingId) {
        return jdbc.sql("SELECT " + POSTING_COLUMNS + " FROM postings WHERE posting_id = :id").param("id", postingId)
                .query(this::posting).optional();
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public Optional<Posting> findPostingByKey(String postingKey) {
        return jdbc.sql("SELECT " + POSTING_COLUMNS + " FROM postings WHERE posting_key = :k").param("k", postingKey)
                .query(this::posting).optional();
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public Optional<UUID> findReversalOf(UUID postingId) {
        return jdbc.sql("SELECT posting_id FROM postings WHERE reverses_posting_id = :id").param("id", postingId)
                .query(UUID.class).optional();
    }

    private Posting posting(ResultSet rs, int i) throws SQLException {
        UUID id = rs.getObject("posting_id", UUID.class);
        List<Leg> legs = jdbc.sql("SELECT account_id, side, amount_minor, currency FROM ledger_entries WHERE posting_id = :id ORDER BY leg_no")
                .param("id", id)
                .query((r, n) -> new Leg(r.getObject(1, UUID.class), Side.valueOf(r.getString(2)), r.getLong(3), r.getString(4)))
                .list();
        return new Posting(id, rs.getString("posting_key"), rs.getLong("posting_sequence"), rs.getString("currency"),
                rs.getObject("value_date", java.time.LocalDate.class), rs.getString("fingerprint"),
                rs.getObject("reverses_posting_id", UUID.class), rs.getString("reason_code"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(), legs);
    }
}
