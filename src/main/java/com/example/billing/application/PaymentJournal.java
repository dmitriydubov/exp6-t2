package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Writes the outbox events and audit entries of payment transitions in the transaction of the transition.
 */
public record PaymentJournal(OutboxRepository outbox, AuditService audit, IdGenerator ids, Clock clock) {

    private static final String PAYMENT = "PAYMENT";
    private static final String INVOICE = "INVOICE";
    private static final String INVOICE_PAID = "INVOICE_PAID";
    private static final String PAYMENT_REFUNDED = "PAYMENT_REFUNDED";

    public void paymentSucceeded(Payment payment) {
        audit.append(PAYMENT, payment.id(), "PAYMENT_SUCCEEDED", "invoiceId=" + payment.invoiceId()
                + ",amount=" + payment.amount() + ",chargeId=" + payment.chargeId());
    }

    public void invoicePaid(Invoice invoice, Payment payment, Instant paidAt) {
        outbox.append(event(INVOICE, invoice.id(), INVOICE_PAID, payload(
                "invoiceId", invoice.id(),
                "accountId", invoice.accountId(),
                "subscriptionId", invoice.subscriptionId(),
                "paymentId", payment.id(),
                "amount", payment.amount().toString(),
                "paidAt", paidAt.toString())));
        audit.append(INVOICE, invoice.id(), INVOICE_PAID, "total=" + invoice.total());
    }

    public void paymentFailed(Payment payment) {
        outbox.append(event(PAYMENT, payment.id(), "PAYMENT_FAILED", payload(
                "paymentId", payment.id(),
                "invoiceId", payment.invoiceId(),
                "reason", payment.failureReason())));
    }

    public void paymentRefunded(Payment payment, Refund refund) {
        outbox.append(event(PAYMENT, payment.id(), PAYMENT_REFUNDED, payload(
                "paymentId", payment.id(),
                "refundId", refund.id(),
                "amount", refund.amount().toString(),
                "refundedTotal", payment.refundedAmount().toString())));
        audit.append(PAYMENT, payment.id(), PAYMENT_REFUNDED, "refundId=" + refund.id()
                + ",amount=" + refund.amount() + ",refundedTotal=" + payment.refundedAmount());
    }

    private OutboxEvent event(String aggregateType, String aggregateId, String eventType, Map<String, String> payload) {
        return new OutboxEvent(ids.nextId(), aggregateType, aggregateId, eventType, payload, clock.instant());
    }

    private static Map<String, String> payload(String... namesAndValues) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (int index = 0; index < namesAndValues.length; index += 2) {
            fields.put(namesAndValues[index], namesAndValues[index + 1]);
        }
        return fields;
    }
}
