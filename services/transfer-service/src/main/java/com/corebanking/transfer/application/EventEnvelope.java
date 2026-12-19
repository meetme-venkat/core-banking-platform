package com.corebanking.transfer.application;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;

/** The platform event envelope (contracts/schemas/envelope/EventEnvelope.v1.json). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EventEnvelope<P>(
        UUID eventId,
        String eventType,
        int eventVersion,
        String source,
        String aggregateType,
        UUID aggregateId,
        long aggregateVersion,
        Instant occurredAt,
        String correlationId,
        String causationId,
        String traceparent,
        P payload) {
}
