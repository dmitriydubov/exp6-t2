package com.example.billing.application;

import com.example.billing.domain.OutboxMessage;
import java.time.Clock;

/**
 * Hands unpublished outbox events to the publisher in creation order and marks each one published; a publisher
 * failure stops the batch at that event, and the next run starts from it.
 */
public record OutboxPublishingService(OutboxRepository outbox, OutboxEventPublisher publisher, Clock clock) {

    private static final int BATCH_SIZE = 100;

    public void publishPending() {
        for (OutboxMessage message : outbox.findUnpublished(BATCH_SIZE)) {
            publisher.publish(message);
            outbox.markPublished(message.id(), clock.instant());
        }
    }
}
