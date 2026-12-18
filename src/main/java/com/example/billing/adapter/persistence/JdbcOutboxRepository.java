package com.example.billing.adapter.persistence;

import com.example.billing.application.OutboxRepository;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.OutboxMessage;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Relational outbox: events are stored with a JSON payload and published in {@code seq} order.
 */
public class JdbcOutboxRepository implements OutboxRepository {

    private static final String COLUMNS = "id, aggregate_type, aggregate_id, event_type, payload, created_at";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcOutboxRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void append(OutboxEvent event) {
        JdbcRepositorySupport.insertRow(jdbc, "outbox_events", COLUMNS,
                event.id(),
                event.aggregateType(),
                event.aggregateId(),
                event.eventType(),
                json.writeValueAsString(event.payload()),
                JdbcRepositorySupport.toUtc(event.createdAt()));
    }

    @Override
    public List<OutboxMessage> findUnpublished(int limit) {
        String sql = "SELECT seq, " + COLUMNS + " FROM outbox_events WHERE published_at IS NULL "
                + "ORDER BY seq ASC LIMIT :limit";
        return JdbcRepositorySupport.queryList(jdbc, sql, Map.of("limit", limit), JdbcOutboxRepository::mapMessage);
    }

    @Override
    public void markPublished(String id, Instant publishedAt) {
        JdbcRepositorySupport.execute(jdbc,
                "UPDATE outbox_events SET published_at = :publishedAt WHERE id = :id AND published_at IS NULL",
                JdbcRepositorySupport.params("publishedAt", JdbcRepositorySupport.toUtc(publishedAt), "id", id));
    }

    private static OutboxMessage mapMessage(ResultSet rs) throws SQLException {
        return new OutboxMessage(
                rs.getString("id"),
                rs.getLong("seq"),
                rs.getString("aggregate_type"),
                rs.getString("aggregate_id"),
                rs.getString("event_type"),
                rs.getString("payload"),
                JdbcRepositorySupport.readInstant(rs, "created_at")
        );
    }
}
