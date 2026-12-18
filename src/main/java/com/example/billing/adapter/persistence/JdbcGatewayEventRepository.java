package com.example.billing.adapter.persistence;

import com.example.billing.application.GatewayEventRepository;
import com.example.billing.domain.GatewayEvent;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational store of accepted webhook events keyed by the gateway event id.
 */
public class JdbcGatewayEventRepository implements GatewayEventRepository {

    private static final String COLUMNS = "event_id, event_type, merchant_reference, charge_id, occurred_at, received_at";

    private final JdbcClient jdbc;

    public JdbcGatewayEventRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfAbsent(GatewayEvent event, Instant receivedAt) {
        return JdbcRepositorySupport.tryInsertRow(jdbc, "payment_gateway_events", COLUMNS,
                event.eventId(),
                event.type().wireName(),
                event.merchantReference(),
                event.chargeId(),
                JdbcRepositorySupport.toUtc(event.occurredAt()),
                JdbcRepositorySupport.toUtc(receivedAt));
    }
}
