package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface InvoiceRepository {

    Optional<Invoice> findById(String id);

    /**
     * Reads the invoice and holds its row lock until the end of the current transaction.
     */
    Optional<Invoice> lockById(String id);

    List<Invoice> findByAccount(String accountId);

    List<Invoice> findBySubscription(String subscriptionId);

    void insert(Invoice invoice);

    void updateStatus(String id, InvoiceStatus status, Instant paidAt);

    /**
     * Moves an OPEN invoice to PAID; {@code false} means the invoice was not OPEN.
     */
    boolean markPaid(String id, Instant paidAt);
}
