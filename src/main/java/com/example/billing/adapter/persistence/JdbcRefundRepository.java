package com.example.billing.adapter.persistence;

import com.example.billing.application.RefundRepository;
import com.example.billing.domain.Money;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for payment refunds; lists keep the creation order by {@code seq}.
 */
public class JdbcRefundRepository implements RefundRepository {

    private static final String COLUMNS = "id, payment_id, idempotency_key, status, amount, gateway_refund_id, "
            + "failure_reason, created_at, updated_at";
    private static final String PENDING = RefundStatus.PENDING.name();

    private final JdbcClient jdbc;
    private final JdbcRows<Refund> rows;

    public JdbcRefundRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
        this.rows = new JdbcRows<>(jdbc, COLUMNS, JdbcRefundRepository::mapRefund);
    }

    @Override
    public Optional<Refund> findById(String id) {
        return rows.one("FROM refunds WHERE id = :id", Map.of("id", id));
    }

    @Override
    public List<Refund> findByPayment(String paymentId) {
        return rows.list("FROM refunds WHERE payment_id = :paymentId ORDER BY seq ASC", Map.of("paymentId", paymentId));
    }

    @Override
    public Optional<Refund> findByIdempotencyKey(String paymentId, String idempotencyKey) {
        return rows.one("FROM refunds WHERE payment_id = :paymentId AND idempotency_key = :key",
                JdbcRepositorySupport.params("paymentId", paymentId, "key", idempotencyKey));
    }

    @Override
    public Money sumPending(String paymentId) {
        BigDecimal sum = jdbc.sql("SELECT COALESCE(SUM(amount), 0) FROM refunds "
                        + "WHERE payment_id = :paymentId AND status = :pending")
                .params(JdbcRepositorySupport.params("paymentId", paymentId, "pending", PENDING))
                .query(BigDecimal.class)
                .single();
        return Money.ofDecimal(sum);
    }

    @Override
    public List<Refund> findPendingCreatedUpTo(Instant cutoff, int limit) {
        Map<String, Object> values = JdbcRepositorySupport.params("cutoff", JdbcRepositorySupport.toUtc(cutoff),
                "limit", limit);
        values.put("pending", PENDING);
        return rows.list("FROM refunds WHERE status = :pending AND created_at <= :cutoff ORDER BY seq ASC LIMIT :limit", values);
    }

    @Override
    public boolean updatePending(Refund refund) {
        Map<String, Object> values = JdbcRepositorySupport.params("status", refund.status().name(),
                "gatewayRefundId", refund.gatewayRefundId(), "reason", refund.failureReason(), "id", refund.id());
        values.put("updatedAt", JdbcRepositorySupport.toUtc(refund.updatedAt()));
        return JdbcRepositorySupport.updateWhilePending(jdbc, "UPDATE refunds SET status = :status, "
                + "gateway_refund_id = :gatewayRefundId, failure_reason = :reason, updated_at = :updatedAt", values);
    }

    @Override
    public void insert(Refund refund) {
        JdbcRepositorySupport.insertRow(jdbc, "refunds", COLUMNS,
                refund.id(),
                refund.paymentId(),
                refund.idempotencyKey(),
                refund.status().name(),
                refund.amount().asBigDecimal(),
                refund.gatewayRefundId(),
                refund.failureReason(),
                JdbcRepositorySupport.toUtc(refund.createdAt()),
                JdbcRepositorySupport.toUtc(refund.updatedAt()));
    }

    private static Refund mapRefund(ResultSet rs) throws SQLException {
        Money amount = Money.ofDecimal(rs.getBigDecimal("amount"));
        return new Refund(
                rs.getString("id"),
                rs.getString("payment_id"),
                rs.getString("idempotency_key"),
                amount,
                RefundStatus.valueOf(rs.getString("status")),
                rs.getString("gateway_refund_id"),
                rs.getString("failure_reason"),
                JdbcRepositorySupport.readInstant(rs, "created_at"),
                JdbcRepositorySupport.readInstant(rs, "updated_at")
        );
    }
}
