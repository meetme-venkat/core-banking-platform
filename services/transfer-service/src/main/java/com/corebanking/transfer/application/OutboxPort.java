package com.corebanking.transfer.application;

/** Port: writes an event to the outbox in the caller's transaction (ADR-003). */
public interface OutboxPort {

    void append(EventEnvelope<?> envelope, String topic, String partitionKey);
}
