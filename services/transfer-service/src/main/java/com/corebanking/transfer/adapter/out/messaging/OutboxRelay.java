package com.corebanking.transfer.adapter.out.messaging;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes outbox rows to Kafka (ADR-003). Rows are locked with SKIP LOCKED so several instances can run.
 * A row is marked published only after the broker acknowledged it; a failure stops the batch to keep order.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int batchSize;
    private final Duration sendTimeout;

    public OutboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, TransactionTemplate tx, Clock clock,
                       MeterRegistry meters,
                       @Value("${transfer.outbox.batch-size:100}") int batchSize,
                       @Value("${transfer.outbox.send-timeout:5s}") Duration sendTimeout) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.tx = tx;
        this.clock = clock;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
        Gauge.builder("banking.outbox.pending", this, OutboxRelay::pending).register(meters);
        Gauge.builder("banking.outbox.oldest.age", this, OutboxRelay::oldestAgeSeconds).baseUnit("seconds").register(meters);
    }

    record Row(UUID id, String topic, String key, String envelope) {
    }

    @Scheduled(fixedDelayString = "${transfer.outbox.poll-interval:500ms}")
    public void publishPending() {
        Integer published = tx.execute(status -> {
            List<Row> rows = jdbc.sql("""
                    SELECT id, topic, partition_key, envelope::text FROM outbox_events
                    WHERE published_at IS NULL ORDER BY created_at LIMIT :n FOR UPDATE SKIP LOCKED""")
                    .param("n", batchSize)
                    .query((rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)))
                    .list();
            int done = 0;
            for (Row row : rows) {
                try {
                    kafka.send(row.topic(), row.key(), row.envelope()).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
                    jdbc.sql("UPDATE outbox_events SET published_at = :now, attempts = attempts + 1 WHERE id = :id")
                            .param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)).param("id", row.id()).update();
                    done++;
                } catch (Exception e) {
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    String error = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
                    jdbc.sql("UPDATE outbox_events SET attempts = attempts + 1, last_error = :err WHERE id = :id")
                            .param("err", error.substring(0, Math.min(error.length(), 500))).param("id", row.id()).update();
                    log.warn("Outbox publish failed eventId={} topic={} errorCode=OUTBOX_PUBLISH_FAILED", row.id(), row.topic());
                    break; // keep per-aggregate order: retry this row first next time
                }
            }
            return done;
        });
        if (published != null && published > 0) {
            log.debug("Outbox published {} events", published);
        }
    }

    double pending() {
        return jdbc.sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL").query(Long.class).single();
    }

    double oldestAgeSeconds() {
        return jdbc.sql("SELECT COALESCE(EXTRACT(EPOCH FROM (now() - min(created_at))), 0) FROM outbox_events WHERE published_at IS NULL")
                .query(Double.class).single();
    }
}
