package com.example.billing.adapter.persistence;

import com.example.billing.application.PaymentRepository;
import com.example.billing.domain.Money;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for gateway payments; lists keep the creation order by {@code seq}.
 */
public class JdbcPaymentRepository implements PaymentRepository {

    private static final String COLUMNS = "id, invoice_id, account_id, idempotency_key, amount, refunded_amount, "
            + "status, charge_id, failure_reason, attempts, created_at, updated_at";
    private static final String PENDING = PaymentStatus.PENDING.name();

    private final JdbcClient jdbc;
    private final JdbcRows<Payment> rows;

    public JdbcPaymentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
        this.rows = new JdbcRows<>(jdbc, COLUMNS, JdbcPaymentRepository::mapPayment);
    }

    @Override
    public Optional<Payment> findByIdempotencyKey(String invoiceId, String idempotencyKey) {
        return rows.one("FROM payments WHERE invoice_id = :invoiceId AND idempotency_key = :key",
                JdbcRepositorySupport.params("invoiceId", invoiceId, "key", idempotencyKey));
    }

    @Override
    public Optional<Payment> findById(String id) {
        return rows.one("FROM payments WHERE id = :id", Map.of("id", id));
    }

    @Override
    public Optional<Payment> findPendingByInvoice(String invoiceId) {
        return rows.one("FROM payments WHERE invoice_id = :invoiceId AND status = :pending ORDER BY seq ASC LIMIT 1",
                JdbcRepositorySupport.params("invoiceId", invoiceId, "pending", PENDING));
    }

    @Override
    public List<Payment> findByInvoice(String invoiceId) {
        return rows.list("FROM payments WHERE invoice_id = :invoiceId ORDER BY seq ASC", Map.of("invoiceId", invoiceId));
    }

    @Override
    public List<Payment> findPendingCreatedUpTo(Instant cutoff, int limit) {
        return rows.list("FROM payments WHERE status = :pending AND created_at <= :cutoff ORDER BY seq ASC LIMIT :limit",
                JdbcRepositorySupport.params("pending", PENDING, "cutoff", JdbcRepositorySupport.toUtc(cutoff),
                        "limit", limit));
    }

    @Override
    public Optional<Payment> lockById(String id) {
        return rows.one("FROM payments WHERE id = :id FOR UPDATE", Map.of("id", id));
    }

    @Override
    public void insert(Payment payment) {
        JdbcRepositorySupport.insertRow(jdbc, "payments", COLUMNS,
                payment.id(),
                payment.invoiceId(),
                payment.accountId(),
                payment.idempotencyKey(),
                payment.amount().asBigDecimal(),
                payment.refundedAmount().asBigDecimal(),
                payment.status().name(),
                payment.chargeId(),
                payment.failureReason(),
                payment.attempts(),
                JdbcRepositorySupport.toUtc(payment.createdAt()),
                JdbcRepositorySupport.toUtc(payment.updatedAt()));
    }

    @Override
    public boolean updatePending(Payment payment) {
        return JdbcRepositorySupport.updateWhilePending(jdbc, "UPDATE payments SET status = :status, "
                + "charge_id = :chargeId, failure_reason = :reason, attempts = :attempts, updated_at = :updatedAt",
                JdbcRepositorySupport.params(
                        "status", payment.status().name(),
                        "chargeId", payment.chargeId(),
                        "reason", payment.failureReason(),
                        "attempts", payment.attempts(),
                        "updatedAt", JdbcRepositorySupport.toUtc(payment.updatedAt()),
                        "id", payment.id()));
    }

    @Override
    public void updateRefunds(Payment payment) {
        Map<String, Object> values = JdbcRepositorySupport.params("refunded", payment.refundedAmount().asBigDecimal(),
                "status", payment.status().name(), "updatedAt", JdbcRepositorySupport.toUtc(payment.updatedAt()));
        values.put("id", payment.id());
        JdbcRepositorySupport.execute(jdbc, "UPDATE payments SET refunded_amount = :refunded, status = :status, "
                + "updated_at = :updatedAt WHERE id = :id", values);
    }

    private static Payment mapPayment(ResultSet rs) throws SQLException {
        Money amount = Money.ofDecimal(rs.getBigDecimal("amount"));
        Money refunded = Money.ofDecimal(rs.getBigDecimal("refunded_amount"));
        return new Payment(
                rs.getString("id"),
                rs.getString("invoice_id"),
                rs.getString("account_id"),
                rs.getString("idempotency_key"),
                amount,
                refunded,
                PaymentStatus.valueOf(rs.getString("status")),
                rs.getString("charge_id"),
                rs.getString("failure_reason"),
                rs.getInt("attempts"),
                JdbcRepositorySupport.readInstant(rs, "created_at"),
                JdbcRepositorySupport.readInstant(rs, "updated_at")
        );
    }
}
