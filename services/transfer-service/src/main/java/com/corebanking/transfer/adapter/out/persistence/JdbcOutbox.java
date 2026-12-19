package com.corebanking.transfer.adapter.out.persistence;

import com.corebanking.transfer.application.EventEnvelope;
import com.corebanking.transfer.application.OutboxPort;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Component
class JdbcOutbox implements OutboxPort {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    JdbcOutbox(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY) // never outside the business transaction
    public void append(EventEnvelope<?> e, String topic, String partitionKey) {
        jdbc.sql("""
                INSERT INTO outbox_events (id, topic, partition_key, event_type, aggregate_id, envelope, created_at)
                VALUES (:id, :topic, :key, :type, :agg, CAST(:envelope AS jsonb), :at)""")
                .param("id", e.eventId()).param("topic", topic).param("key", partitionKey).param("type", e.eventType())
                .param("agg", e.aggregateId()).param("envelope", json.writeValueAsString(e))
                .param("at", OffsetDateTime.ofInstant(e.occurredAt(), ZoneOffset.UTC)).update();
    }
}
