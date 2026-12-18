package com.example.billing.domain;

import java.time.Instant;

/**
 * Stored outbox event awaiting publication; {@code payload} is the JSON object of the event.
 */
public record OutboxMessage(
        String id,
        long seq,
        String aggregateType,
        String aggregateId,
        String eventType,
        String payload,
        Instant createdAt
) {
}
