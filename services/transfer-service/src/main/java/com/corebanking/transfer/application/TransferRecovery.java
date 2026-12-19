package com.corebanking.transfer.application;

import com.corebanking.transfer.domain.ErrorCode;
import com.corebanking.transfer.domain.TransferStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Settles transfers whose outcome is not known yet, never by guessing:
 * POSTING_UNKNOWN and stale RISK_APPROVED (the process may have died mid-call) are re-posted with the same postingKey,
 * which the ledger turns into a replay if the first call landed. Stale REQUESTED/VALIDATED never reached the ledger
 * call, so they are failed with posted=false.
 */
@Component
public class TransferRecovery {

    private static final Logger log = LoggerFactory.getLogger(TransferRecovery.class);

    private final TransferStore store;
    private final TransferProcessor processor;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Duration staleAfter;
    private final Duration unknownRetryAfter;
    private final int batchSize;

    public TransferRecovery(TransferStore store, TransferProcessor processor, TransactionTemplate tx, Clock clock,
                            JdbcClient jdbc, MeterRegistry meters,
                            @Value("${transfer.recovery.stale-after:60s}") Duration staleAfter,
                            @Value("${transfer.recovery.unknown-retry-after:5s}") Duration unknownRetryAfter,
                            @Value("${transfer.recovery.batch-size:200}") int batchSize) {
        this.store = store;
        this.processor = processor;
        this.tx = tx;
        this.clock = clock;
        this.staleAfter = staleAfter;
        this.unknownRetryAfter = unknownRetryAfter;
        this.batchSize = batchSize;
        Gauge.builder("banking.transfer.posting_unknown", jdbc,
                j -> j.sql("SELECT count(*) FROM transfers WHERE status = 'POSTING_UNKNOWN'").query(Long.class).single()).register(meters);
        Gauge.builder("banking.transfer.posting_unknown.oldest.age", jdbc,
                j -> j.sql("SELECT COALESCE(EXTRACT(EPOCH FROM (now() - min(updated_at))), 0) FROM transfers WHERE status = 'POSTING_UNKNOWN'")
                        .query(Double.class).single()).baseUnit("seconds").register(meters);
    }

    @Scheduled(fixedDelayString = "${transfer.recovery.interval:2s}")
    public void run() {
        resolveUnknown();
        failInterrupted();
    }

    void resolveUnknown() {
        List<Transfer> due = tx.execute(s -> store.lockStale(List.of(TransferStatus.POSTING_UNKNOWN), clock.instant().minus(unknownRetryAfter), batchSize));
        List<Transfer> stuck = tx.execute(s -> store.lockStale(List.of(TransferStatus.RISK_APPROVED), clock.instant().minus(staleAfter), batchSize));
        for (Transfer t : concat(due, stuck)) {
            log.info("Resolving transfer transferId={} status={} attempts={}", t.transferId(), t.status(), t.postingAttempts());
            processor.post(t, t.status());
        }
    }

    void failInterrupted() {
        List<Transfer> stale = tx.execute(s -> store.lockStale(List.of(TransferStatus.REQUESTED, TransferStatus.VALIDATED),
                clock.instant().minus(staleAfter), 50));
        for (Transfer t : stale) {
            log.warn("Transfer interrupted before posting transferId={} status={} errorCode=TRANSFER_INTERRUPTED", t.transferId(), t.status());
            processor.fail(t, t.status(), ErrorCode.TRANSFER_INTERRUPTED);
        }
    }

    private static List<Transfer> concat(List<Transfer> a, List<Transfer> b) {
        return java.util.stream.Stream.concat(a == null ? java.util.stream.Stream.empty() : a.stream(),
                b == null ? java.util.stream.Stream.empty() : b.stream()).toList();
    }
}
