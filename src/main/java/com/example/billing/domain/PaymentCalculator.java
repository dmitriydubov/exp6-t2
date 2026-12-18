package com.example.billing.domain;

import java.time.Instant;
import java.util.Optional;

/**
 * Pure transitions of payments: opening, counting gateway calls, settling and accumulating refunds.
 */
public final class PaymentCalculator {

    private PaymentCalculator() {
    }

    public static Payment open(String id, Invoice invoice, String idempotencyKey, Instant now) {
        return new Payment(id, invoice.id(), invoice.accountId(), idempotencyKey, invoice.total(), Money.ZERO,
                PaymentStatus.PENDING, null, null, 0, now, now);
    }

    public static Payment counted(Payment payment, int attempts) {
        return payment.with(new PaymentState(payment.refundedAmount(), payment.status(), payment.chargeId(),
                payment.failureReason(), attempts, payment.updatedAt()));
    }

    public static Payment resolve(Payment payment, PaymentResolution resolution, Instant now) {
        String chargeId = Optional.ofNullable(resolution.chargeId()).orElse(payment.chargeId());
        return payment.with(new PaymentState(payment.refundedAmount(), resolution.status(), chargeId,
                resolution.failureReason(), payment.attempts(), now));
    }

    public static Payment refunded(Payment payment, Money refundAmount, Instant now) {
        Money refundedTotal = payment.refundedAmount().add(refundAmount);
        PaymentStatus status = refundedTotal.compareTo(payment.amount()) < 0
                ? PaymentStatus.PARTIALLY_REFUNDED
                : PaymentStatus.REFUNDED;
        return payment.with(new PaymentState(refundedTotal, status, payment.chargeId(), payment.failureReason(),
                payment.attempts(), now));
    }

    public static Money refundableBalance(Payment payment, Money pendingRefunds) {
        return payment.amount().subtract(payment.refundedAmount()).subtract(pendingRefunds);
    }
}
