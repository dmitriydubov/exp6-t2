package com.example.billing.application;

import com.example.billing.domain.GatewayEvent;
import com.example.billing.domain.Payment;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transaction boundary of the payment write steps: every method is one short database transaction without gateway
 * calls; the services call it between gateway calls.
 */
public class PaymentLedger {

    private final PaymentSteps steps;

    public PaymentLedger(PaymentSteps steps) {
        this.steps = steps;
    }

    @Transactional
    public PaymentResult open(String invoiceId, String idempotencyKey) {
        return steps.open(invoiceId, idempotencyKey);
    }

    @Transactional
    public Payment recordCharge(String paymentId, Attempted<ChargeReply> attempted) {
        return steps.recordCharge(paymentId, attempted);
    }

    @Transactional
    public WebhookOutcome applyEvent(GatewayEvent event) {
        return steps.applyEvent(event);
    }

    @Transactional
    public SettlementEffect recordLookup(String paymentId, GatewayReply<ChargeReply> reply) {
        return steps.recordLookup(paymentId, reply);
    }
}
