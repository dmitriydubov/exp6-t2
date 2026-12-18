package com.example.billing.application;

import com.example.billing.domain.OutboxMessage;

/**
 * Delivery of outbox events to other services; a failure stops the current batch.
 */
public interface OutboxEventPublisher {

    void publish(OutboxMessage message);
}
