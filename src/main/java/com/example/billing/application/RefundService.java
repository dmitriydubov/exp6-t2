package com.example.billing.application;

import com.example.billing.domain.Money;
import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundDraft;

/**
 * Refunds a settled payment in part or in full: records the refund as PENDING, calls the gateway outside any database
 * transaction with retries, and records the outcome.
 */
public record RefundService(
        RefundLedger ledger,
        PaymentRepository payments,
        PaymentGateway gateway,
        GatewayRetry retry
) {

    public RefundResult refund(CreateRefundCommand command) {
        String paymentId = InputValidator.requireKey(command.paymentId(), "paymentId");
        String idempotencyKey = InputValidator.requireKey(command.idempotencyKey(), "idempotencyKey");
        Money amount = AmountValidator.requirePositiveAmount(command.amount(), "amount");
        RefundResult opened = ledger.open(new RefundDraft(paymentId, idempotencyKey, amount));
        if (opened.replayed()) {
            return opened;
        }
        Refund refund = opened.refund();
        RefundOrder order = new RefundOrder(refund.id(), chargeIdOf(paymentId), refund.amount());
        Attempted<RefundReply> attempted = retry.call(() -> gateway.refund(order));
        return new RefundResult(ledger.recordRefund(refund.id(), attempted.reply()), false);
    }

    private String chargeIdOf(String paymentId) {
        return payments.findById(paymentId).map(Payment::chargeId)
                .orElseThrow(() -> BillingException.notFound(paymentId));
    }
}
