package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentCalculator;
import com.example.billing.domain.PaymentResolution;
import com.example.billing.domain.PaymentStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/**
 * Moves a pending payment to its resolution inside the caller's transaction: the invoice row is locked first, the
 * payment changes only while it is still PENDING, and the invoice, outbox and audit follow in the same transaction.
 */
public record PaymentSettler(
        InvoiceRepository invoices,
        PaymentRepository payments,
        PaymentJournal journal,
        Clock clock
) {

    /**
     * Locks the invoice of the payment and re-reads the payment; empty when it is no longer PENDING.
     */
    public Optional<LockedPayment> lockPending(String paymentId) {
        String invoiceId = require(paymentId).invoiceId();
        Invoice invoice = invoices.lockById(invoiceId).orElseThrow(() -> BillingException.notFound(invoiceId));
        return Optional.of(require(paymentId))
                .filter(payment -> payment.status() == PaymentStatus.PENDING)
                .map(payment -> new LockedPayment(invoice, payment));
    }

    /**
     * Applies the resolution; empty when another path closed the payment first, and then nothing is written.
     */
    public Optional<Payment> apply(LockedPayment locked, PaymentResolution resolution) {
        Payment updated = PaymentCalculator.resolve(locked.payment(), resolution, clock.instant());
        if (!payments.updatePending(updated)) {
            return Optional.empty();
        }
        recordConsequences(locked.invoice(), updated, resolution);
        return Optional.of(updated);
    }

    private void recordConsequences(Invoice invoice, Payment updated, PaymentResolution resolution) {
        if (updated.status() == PaymentStatus.SUCCEEDED) {
            recordPaid(invoice, updated, resolution.paidAt());
        } else if (updated.status() == PaymentStatus.FAILED) {
            journal.paymentFailed(updated);
        }
    }

    private void recordPaid(Invoice invoice, Payment payment, Instant paidAt) {
        journal.paymentSucceeded(payment);
        if (invoices.markPaid(invoice.id(), paidAt)) {
            journal.invoicePaid(invoice, payment, paidAt);
        }
    }

    private Payment require(String paymentId) {
        return payments.findById(paymentId).orElseThrow(() -> BillingException.notFound(paymentId));
    }
}
