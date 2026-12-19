package com.corebanking.ledger.adapter.out.persistence;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Re-checks the ledger from the journal itself: every posting balanced, every cached balance equal to the sum of
 * its entries. Anything non-zero is a P1 and the first thing an RCA should look at.
 */
@Component
public class InvariantMonitor {

    private static final Logger log = LoggerFactory.getLogger(InvariantMonitor.class);

    private final JdbcClient jdbc;
    private final AtomicLong unbalancedPostings = new AtomicLong();
    private final AtomicLong balanceDrift = new AtomicLong();

    InvariantMonitor(JdbcClient jdbc, MeterRegistry meters) {
        this.jdbc = jdbc;
        Gauge.builder("banking.ledger.invariant.violations", unbalancedPostings, AtomicLong::get)
                .tag("invariant", "posting_balanced").register(meters);
        Gauge.builder("banking.ledger.invariant.violations", balanceDrift, AtomicLong::get)
                .tag("invariant", "balance_matches_entries").register(meters);
    }

    @Scheduled(fixedDelayString = "${ledger.invariants.interval:60s}", initialDelayString = "${ledger.invariants.initial-delay:10s}")
    public void check() {
        long unbalanced = jdbc.sql("""
                SELECT count(*) FROM (
                  SELECT p.posting_id FROM postings p LEFT JOIN ledger_entries e ON e.posting_id = p.posting_id
                  GROUP BY p.posting_id
                  HAVING COALESCE(SUM(CASE WHEN e.side = 'DEBIT' THEN e.amount_minor END), 0)
                      <> COALESCE(SUM(CASE WHEN e.side = 'CREDIT' THEN e.amount_minor END), 0)
                      OR count(e.posting_id) < 2) x""").query(Long.class).single();
        long drift = jdbc.sql("""
                SELECT count(*) FROM ledger_accounts a LEFT JOIN (
                  SELECT account_id, SUM(CASE WHEN side = 'CREDIT' THEN amount_minor ELSE -amount_minor END) AS s
                  FROM ledger_entries GROUP BY account_id) e ON e.account_id = a.account_id
                WHERE a.balance_minor <> COALESCE(e.s, 0)""").query(Long.class).single();
        unbalancedPostings.set(unbalanced);
        balanceDrift.set(drift);
        if (unbalanced > 0 || drift > 0) {
            log.error("Ledger invariant violated unbalancedPostings={} balanceDrift={} errorCode=LEDGER_INVARIANT_VIOLATION",
                    unbalanced, drift);
        }
    }

    public long unbalancedPostings() {
        return unbalancedPostings.get();
    }

    public long balanceDrift() {
        return balanceDrift.get();
    }
}
