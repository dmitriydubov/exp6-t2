package com.example.billing.application;

import com.example.billing.domain.GatewayEvent;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentCalculator;
import com.example.billing.domain.PaymentResolution;
import java.time.Clock;
import java.util.Optional;

/**
 * Write steps of a payment around gateway calls: opening it as PENDING and recording the outcome of a charge, a
 * webhook event or a status lookup. Each step runs in the transaction {@link PaymentLedger} opens; none calls the
 * gateway.
 */
public record PaymentSteps(
        InvoiceGuard invoices,
        PaymentRepository payments,
        GatewayEventRepository events,
        PaymentSettler settler,
        IdGenerator ids,
        Clock clock
) {

    public PaymentResult open(String invoiceId, String idempotencyKey) {
        Invoice invoice = invoices.lock(invoiceId);
        Optional<Payment> existing = payments.findByIdempotencyKey(invoiceId, idempotencyKey);
        if (existing.isPresent()) {
            return new PaymentResult(existing.get(), true);
        }
        invoices.requireSettleable(invoice);
        Payment created = PaymentCalculator.open(ids.nextId(), invoice, idempotencyKey, clock.instant());
        payments.insert(created);
        return new PaymentResult(created, false);
    }

    public Payment recordCharge(String paymentId, Attempted<ChargeReply> attempted) {
        PaymentResolution resolution = ChargeResolutions.ofCharge(attempted.reply(), clock.instant());
        return settler.lockPending(paymentId)
                .map(locked -> locked.withPayment(PaymentCalculator.counted(locked.payment(), attempted.attempts())))
                .flatMap(locked -> settler.apply(locked, resolution))
                .orElseGet(() -> require(paymentId));
    }

    /**
     * Stores the event first, so a redelivery of the same event id waits for the first delivery and then changes
     * nothing; an event about an unknown or already settled payment is stored too.
     */
    public WebhookOutcome applyEvent(GatewayEvent event) {
        if (!events.insertIfAbsent(event, clock.instant())) {
            return WebhookOutcome.DUPLICATE;
        }
        if (payments.findById(event.merchantReference()).isEmpty()) {
            return WebhookOutcome.UNKNOWN_PAYMENT;
        }
        return settler.lockPending(event.merchantReference())
                .flatMap(locked -> settler.apply(locked, ChargeResolutions.ofEvent(event)))
                .map(applied -> WebhookOutcome.APPLIED)
                .orElse(WebhookOutcome.ALREADY_FINAL);
    }

    public SettlementEffect recordLookup(String paymentId, GatewayReply<ChargeReply> reply) {
        return ChargeResolutions.ofLookup(reply, clock.instant())
                .flatMap(resolution -> settler.lockPending(paymentId)
                        .flatMap(locked -> settler.apply(locked, resolution)))
                .map(settled -> SettlementEffect.settled(settled.status()))
                .orElseGet(() -> SettlementEffect.untouched(require(paymentId).status()));
    }

    private Payment require(String paymentId) {
        return payments.findById(paymentId).orElseThrow(() -> BillingException.notFound(paymentId));
    }
}
