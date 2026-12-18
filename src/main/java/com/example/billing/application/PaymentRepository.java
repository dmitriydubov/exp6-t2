package com.example.billing.application;

import com.example.billing.domain.Payment;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface PaymentRepository {

    Optional<Payment> findById(String id);

    Optional<Payment> lockById(String id);

    Optional<Payment> findByIdempotencyKey(String invoiceId, String idempotencyKey);

    Optional<Payment> findPendingByInvoice(String invoiceId);

    List<Payment> findByInvoice(String invoiceId);

    List<Payment> findPendingCreatedUpTo(Instant cutoff, int limit);

    void insert(Payment payment);

    /**
     * Writes the payment only while the stored row is still PENDING; {@code false} means another path closed it.
     */
    boolean updatePending(Payment payment);

    void updateRefunds(Payment payment);
}
