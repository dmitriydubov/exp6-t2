package com.example.billing.application;

import com.example.billing.domain.Payment;

/**
 * Pays an invoice through the gateway: records the payment as PENDING, charges the gateway outside any database
 * transaction with retries, and records the outcome.
 */
public record PaymentService(PaymentLedger ledger, PaymentGateway gateway, GatewayRetry retry) {

    public PaymentResult pay(CreatePaymentCommand command) {
        String invoiceId = InputValidator.requireKey(command.invoiceId(), "invoiceId");
        String idempotencyKey = InputValidator.requireKey(command.idempotencyKey(), "idempotencyKey");
        PaymentResult opened = ledger.open(invoiceId, idempotencyKey);
        if (opened.replayed()) {
            return opened;
        }
        Payment payment = opened.payment();
        ChargeOrder order = new ChargeOrder(payment.id(), payment.invoiceId(), payment.amount());
        Attempted<ChargeReply> attempted = retry.call(() -> gateway.charge(order));
        return new PaymentResult(ledger.recordCharge(payment.id(), attempted), false);
    }
}
