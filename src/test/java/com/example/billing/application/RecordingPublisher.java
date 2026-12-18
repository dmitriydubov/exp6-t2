package com.example.billing.application;

import com.example.billing.domain.OutboxMessage;
import java.util.ArrayList;
import java.util.List;

/**
 * Publisher in memory; it can fail on the n-th publication of the next run.
 */
public final class RecordingPublisher implements OutboxEventPublisher {

    public final List<OutboxMessage> published = new ArrayList<>();
    private int failOnCall;
    private int calls;

    @Override
    public void publish(OutboxMessage message) {
        calls++;
        if (calls == failOnCall) {
            throw new IllegalStateException("broker unavailable");
        }
        published.add(message);
    }

    public void failOnCall(int callNumber) {
        this.calls = 0;
        this.failOnCall = callNumber;
    }
}
