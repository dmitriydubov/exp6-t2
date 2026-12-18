package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;
import java.util.List;

/**
 * Reads payments and refunds in the order they were created.
 */
public record PaymentQueryService(
        PaymentRepository payments,
        RefundRepository refunds,
        InvoiceRepository invoices
) {

    public List<Payment> listByInvoice(String rawInvoiceId) {
        String id = InputValidator.requireKey(rawInvoiceId, "invoiceId");
        Invoice invoice = invoices.findById(id).orElseThrow(() -> BillingException.notFound(id));
        return payments.findByInvoice(invoice.id());
    }

    public Payment getById(String rawPaymentId) {
        String id = InputValidator.requireKey(rawPaymentId, "paymentId");
        return payments.findById(id).orElseThrow(() -> BillingException.notFound(id));
    }

    public List<Refund> listRefunds(String rawPaymentId) {
        return refunds.findByPayment(getById(rawPaymentId).id());
    }
}
