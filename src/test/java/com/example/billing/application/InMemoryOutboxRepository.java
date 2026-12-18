package com.example.billing.application;

import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.OutboxMessage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Outbox in append order; {@code seq} starts at 1, the payload is kept as the event's field map.
 */
public final class InMemoryOutboxRepository implements OutboxRepository {

    private final List<OutboxEvent> events = new ArrayList<>();
    private final Map<String, Instant> publishedAt = new HashMap<>();

    @Override
    public void append(OutboxEvent event) {
        events.add(event);
    }

    @Override
    public List<OutboxMessage> findUnpublished(int limit) {
        List<OutboxMessage> unpublished = new ArrayList<>();
        for (int index = 0; index < events.size() && unpublished.size() < limit; index++) {
            OutboxEvent event = events.get(index);
            if (!publishedAt.containsKey(event.id())) {
                unpublished.add(new OutboxMessage(event.id(), index + 1L, event.aggregateType(), event.aggregateId(),
                        event.eventType(), event.payload().toString(), event.createdAt()));
            }
        }
        return unpublished;
    }

    @Override
    public void markPublished(String id, Instant at) {
        publishedAt.putIfAbsent(id, at);
    }

    public List<OutboxEvent> events() {
        return List.copyOf(events);
    }

    public List<OutboxEvent> eventsOfType(String eventType) {
        return events.stream().filter(e -> e.eventType().equals(eventType)).toList();
    }

    public Instant publishedAt(String id) {
        return publishedAt.get(id);
    }
}
