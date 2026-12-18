package com.example.billing.application;

import com.example.billing.domain.GatewayEvent;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

public final class InMemoryGatewayEventRepository implements GatewayEventRepository {

    private final Map<String, GatewayEvent> events = new LinkedHashMap<>();
    private final Map<String, Instant> receivedAt = new LinkedHashMap<>();

    @Override
    public boolean insertIfAbsent(GatewayEvent event, Instant at) {
        if (events.putIfAbsent(event.eventId(), event) != null) {
            return false;
        }
        receivedAt.put(event.eventId(), at);
        return true;
    }

    public Map<String, GatewayEvent> events() {
        return Map.copyOf(events);
    }

    public Instant receivedAt(String eventId) {
        return receivedAt.get(eventId);
    }
}
