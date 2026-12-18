package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Payment;
import java.util.Optional;

/**
 * Locks an invoice row and admits a settlement of the invoice only while it is OPEN and has no payment in progress.
 */
public record InvoiceGuard(InvoiceRepository invoices, PaymentRepository payments) {

    public Invoice lock(String invoiceId) {
        return invoices.lockById(invoiceId).orElseThrow(() -> BillingException.notFound(invoiceId));
    }

    public void requireSettleable(Invoice invoice) {
        if (invoice.status() != InvoiceStatus.OPEN) {
            throw BillingException.unprocessable("INVOICE_NOT_OPEN", invoice.status().name());
        }
        Optional<Payment> pending = payments.findPendingByInvoice(invoice.id());
        if (pending.isPresent()) {
            throw BillingException.conflict("PAYMENT_IN_PROGRESS", pending.get().id());
        }
    }
}
