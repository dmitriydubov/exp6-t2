package com.example.billing.adapter.scheduling;

import com.example.billing.application.OutboxPublishingService;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Background publication of outbox events.
 */
public class OutboxPublicationJob {

    private final OutboxPublishingService publishing;

    public OutboxPublicationJob(OutboxPublishingService publishing) {
        this.publishing = publishing;
    }

    @Scheduled(
            fixedDelayString = "${billing.outbox.publish-interval}",
            initialDelayString = "${billing.outbox.publish-interval}"
    )
    public void publish() {
        publishing.publishPending();
    }
}
