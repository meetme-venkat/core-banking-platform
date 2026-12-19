package com.corebanking.transfer.adapter.out.persistence;

import com.corebanking.transfer.application.Transfer;
import com.corebanking.transfer.application.TransferStore;
import com.corebanking.transfer.domain.TransferStatus;
import com.corebanking.transfer.support.RequestContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class JdbcTransferStore implements TransferStore {

    private final JdbcClient jdbc;

    JdbcTransferStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static OffsetDateTime utc(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime o = rs.getObject(col, OffsetDateTime.class);
        return o == null ? null : o.toInstant();
    }

    private static Transfer map(ResultSet rs, int i) throws SQLException {
        return new Transfer(rs.getObject("transfer_id", UUID.class), rs.getString("client_id"), rs.getString("idem_key"),
                rs.getString("fingerprint"), rs.getString("initiator"), rs.getObject("initiator_party_id", UUID.class),
                rs.getObject("debit_account_id", UUID.class), rs.getObject("credit_account_id", UUID.class),
                rs.getLong("amount_minor"), rs.getString("currency"), rs.getString("reference"),
                TransferStatus.valueOf(rs.getString("status")), rs.getString("failure_code"), rs.getString("risk_decision"),
                rs.getString("risk_reasons"), rs.getObject("posting_id", UUID.class), rs.getInt("posting_attempts"),
                instant(rs, "created_at"), instant(rs, "updated_at"), instant(rs, "completed_at"), rs.getLong("version"));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean insert(Transfer t) {
        int rows = jdbc.sql("""
                INSERT INTO transfers (transfer_id, client_id, idem_key, fingerprint, initiator, initiator_party_id,
                    debit_account_id, credit_account_id, amount_minor, currency, reference, status, created_at, updated_at)
                VALUES (:id, :client, :key, :fp, :initiator, :party, :debit, :credit, :amt, :ccy, :ref, 'REQUESTED', :now, :now)
                ON CONFLICT (client_id, idem_key) DO NOTHING""")
                .param("id", t.transferId()).param("client", t.clientId()).param("key", t.idempotencyKey())
                .param("fp", t.fingerprint()).param("initiator", t.initiator()).param("party", t.initiatorPartyId())
                .param("debit", t.debitAccountId()).param("credit", t.creditAccountId()).param("amt", t.amountMinor())
                .param("ccy", t.currency()).param("ref", t.reference()).param("now", utc(t.createdAt())).update();
        if (rows == 1) {
            log(t.transferId(), null, TransferStatus.REQUESTED, null, t.initiator(), t.createdAt());
        }
        return rows == 1;
    }

    @Override
    public Optional<Transfer> find(UUID transferId) {
        return jdbc.sql("SELECT * FROM transfers WHERE transfer_id = :id").param("id", transferId).query(JdbcTransferStore::map).optional();
    }

    @Override
    public Optional<Transfer> findByKey(String clientId, String key) {
        return jdbc.sql("SELECT * FROM transfers WHERE client_id = :c AND idem_key = :k").param("c", clientId).param("k", key)
                .query(JdbcTransferStore::map).optional();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean transition(UUID id, TransferStatus from, TransferStatus to, Change c, String actor, Instant now) {
        if (from != to && !from.canMoveTo(to)) {
            throw new IllegalStateException("Illegal transfer transition " + from + " -> " + to);
        }
        int rows = jdbc.sql("""
                UPDATE transfers SET status = :to, updated_at = :now, version = version + 1,
                    failure_code = COALESCE(:fc, failure_code), risk_decision = COALESCE(:rd, risk_decision),
                    risk_reasons = COALESCE(:rr, risk_reasons), posting_id = COALESCE(:pid, posting_id),
                    posting_attempts = posting_attempts + :inc, completed_at = COALESCE(:done, completed_at)
                WHERE transfer_id = :id AND status = :from""")
                .param("to", to.name()).param("now", utc(now)).param("fc", c.failureCode()).param("rd", c.riskDecision())
                .param("rr", c.riskReasons()).param("pid", c.postingId()).param("inc", c.countAttempt() ? 1 : 0)
                .param("done", utc(c.completedAt())).param("id", id).param("from", from.name()).update();
        if (rows == 1 && from != to) {
            log(id, from, to, c.failureCode(), actor, now);
        }
        return rows == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<Transfer> lockStale(List<TransferStatus> statuses, Instant olderThan, int limit) {
        // back off per attempt: 1x, 2x, 4x, 8x, then 12x the base age (5 s base: at most a minute between tries),
        // so a backlog drains within about a minute of the dependency coming back
        return jdbc.sql("""
                SELECT * FROM transfers
                WHERE status IN (:st)
                  AND updated_at < :older - (LEAST(power(2, posting_attempts), 12) - 1) * (now() - :older)
                ORDER BY updated_at LIMIT :n FOR UPDATE SKIP LOCKED""")
                .param("st", statuses.stream().map(Enum::name).toList()).param("older", utc(olderThan)).param("n", limit)
                .query(JdbcTransferStore::map).list();
    }

    private void log(UUID id, TransferStatus from, TransferStatus to, String failureCode, String actor, Instant now) {
        jdbc.sql("""
                INSERT INTO transfer_state_log (transfer_id, from_status, to_status, failure_code, actor, correlation_id, occurred_at)
                VALUES (:id, :from, :to, :fc, :actor, :cid, :now)""")
                .param("id", id).param("from", from == null ? null : from.name()).param("to", to.name()).param("fc", failureCode)
                .param("actor", actor).param("cid", RequestContext.correlationId()).param("now", utc(now)).update();
    }
}
