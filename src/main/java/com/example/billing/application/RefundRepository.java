package com.example.billing.application;

import com.example.billing.domain.Money;
import com.example.billing.domain.Refund;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface RefundRepository {

    Optional<Refund> findById(String id);

    Optional<Refund> findByIdempotencyKey(String paymentId, String idempotencyKey);

    List<Refund> findByPayment(String paymentId);

    Money sumPending(String paymentId);

    List<Refund> findPendingCreatedUpTo(Instant cutoff, int limit);

    void insert(Refund refund);

    /**
     * Writes the refund only while the stored row is still PENDING; {@code false} means another path closed it.
     */
    boolean updatePending(Refund refund);
}
