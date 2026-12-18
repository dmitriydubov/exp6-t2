package com.example.billing.application;

import com.example.billing.domain.GatewayEvent;
import java.time.Instant;

public interface GatewayEventRepository {

    /**
     * Stores an accepted webhook event; {@code false} means an event with this id was accepted before.
     */
    boolean insertIfAbsent(GatewayEvent event, Instant receivedAt);
}
