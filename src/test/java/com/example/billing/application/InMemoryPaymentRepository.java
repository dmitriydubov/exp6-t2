package com.example.billing.application;

import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Payments in insertion order; the conditional update can be told that another path closed the payment first.
 */
public final class InMemoryPaymentRepository implements PaymentRepository {

    private final Map<String, Payment> rows = new LinkedHashMap<>();
    private final List<String> lockedIds = new ArrayList<>();
    private Payment closedElsewhere;

    @Override
    public Optional<Payment> findById(String id) {
        return Optional.ofNullable(rows.get(id));
    }

    @Override
    public Optional<Payment> lockById(String id) {
        lockedIds.add(id);
        return findById(id);
    }

    @Override
    public Optional<Payment> findByIdempotencyKey(String invoiceId, String idempotencyKey) {
        return rows.values().stream()
                .filter(p -> p.invoiceId().equals(invoiceId) && p.idempotencyKey().equals(idempotencyKey))
                .findFirst();
    }

    @Override
    public Optional<Payment> findPendingByInvoice(String invoiceId) {
        return rows.values().stream()
                .filter(p -> p.invoiceId().equals(invoiceId) && p.status() == PaymentStatus.PENDING)
                .findFirst();
    }

    @Override
    public List<Payment> findByInvoice(String invoiceId) {
        return rows.values().stream().filter(p -> p.invoiceId().equals(invoiceId)).toList();
    }

    @Override
    public List<Payment> findPendingCreatedUpTo(Instant cutoff, int limit) {
        return rows.values().stream()
                .filter(p -> p.status() == PaymentStatus.PENDING && !p.createdAt().isAfter(cutoff))
                .limit(limit)
                .toList();
    }

    @Override
    public void insert(Payment payment) {
        if (rows.putIfAbsent(payment.id(), payment) != null) {
            throw new IllegalStateException("duplicate payment id " + payment.id());
        }
    }

    @Override
    public boolean updatePending(Payment payment) {
        if (closedElsewhere != null) {
            rows.put(closedElsewhere.id(), closedElsewhere);
            closedElsewhere = null;
            return false;
        }
        Payment stored = rows.get(payment.id());
        if (stored == null || stored.status() != PaymentStatus.PENDING) {
            return false;
        }
        rows.put(payment.id(), payment);
        return true;
    }

    @Override
    public void updateRefunds(Payment payment) {
        rows.put(payment.id(), payment);
    }

    /** The next conditional update finds this state stored by another path and reports zero rows. */
    public void closeElsewhereOnNextUpdate(Payment winner) {
        this.closedElsewhere = winner;
    }

    public void store(Payment payment) {
        rows.put(payment.id(), payment);
    }

    public List<Payment> all() {
        return List.copyOf(rows.values());
    }

    public List<String> lockedIds() {
        return List.copyOf(lockedIds);
    }
}
