package com.example.billing.application;

import com.example.billing.domain.Money;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Refunds in insertion order; the conditional update can be told that another path closed the refund first.
 */
public final class InMemoryRefundRepository implements RefundRepository {

    private final Map<String, Refund> rows = new LinkedHashMap<>();
    private Refund closedElsewhere;

    @Override
    public Optional<Refund> findById(String id) {
        return Optional.ofNullable(rows.get(id));
    }

    @Override
    public Optional<Refund> findByIdempotencyKey(String paymentId, String idempotencyKey) {
        return rows.values().stream()
                .filter(r -> r.paymentId().equals(paymentId) && r.idempotencyKey().equals(idempotencyKey))
                .findFirst();
    }

    @Override
    public List<Refund> findByPayment(String paymentId) {
        return rows.values().stream().filter(r -> r.paymentId().equals(paymentId)).toList();
    }

    @Override
    public Money sumPending(String paymentId) {
        return rows.values().stream()
                .filter(r -> r.paymentId().equals(paymentId) && r.status() == RefundStatus.PENDING)
                .map(Refund::amount)
                .reduce(Money.ZERO, Money::add);
    }

    @Override
    public List<Refund> findPendingCreatedUpTo(Instant cutoff, int limit) {
        return rows.values().stream()
                .filter(r -> r.status() == RefundStatus.PENDING && !r.createdAt().isAfter(cutoff))
                .limit(limit)
                .toList();
    }

    @Override
    public void insert(Refund refund) {
        if (rows.putIfAbsent(refund.id(), refund) != null) {
            throw new IllegalStateException("duplicate refund id " + refund.id());
        }
    }

    @Override
    public boolean updatePending(Refund refund) {
        if (closedElsewhere != null) {
            rows.put(closedElsewhere.id(), closedElsewhere);
            closedElsewhere = null;
            return false;
        }
        Refund stored = rows.get(refund.id());
        if (stored == null || stored.status() != RefundStatus.PENDING) {
            return false;
        }
        rows.put(refund.id(), refund);
        return true;
    }

    /** The next conditional update finds this state stored by another path and reports zero rows. */
    public void closeElsewhereOnNextUpdate(Refund winner) {
        this.closedElsewhere = winner;
    }

    public void store(Refund refund) {
        rows.put(refund.id(), refund);
    }

    public List<Refund> all() {
        return List.copyOf(rows.values());
    }
}
