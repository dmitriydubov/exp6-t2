package com.example.billing.application;

import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentCalculator;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundResolution;
import com.example.billing.domain.RefundStatus;
import java.time.Clock;
import java.util.Optional;

/**
 * Moves a pending refund to its resolution inside the caller's transaction: the payment row is locked first, the
 * refund changes only while it is still PENDING, and a successful refund credits the payment in the same transaction.
 */
public record RefundSettler(
        PaymentRepository payments,
        RefundRepository refunds,
        PaymentJournal journal,
        Clock clock
) {

    /**
     * Reads the payment and holds its row lock until the end of the current transaction.
     */
    public Payment lockPayment(String paymentId) {
        return payments.lockById(paymentId).orElseThrow(() -> BillingException.notFound(paymentId));
    }

    /**
     * Locks the payment of the refund and re-reads the refund; empty when it is no longer PENDING.
     */
    public Optional<LockedRefund> lockPending(String refundId) {
        Payment payment = lockPayment(require(refundId).paymentId());
        Refund current = require(refundId);
        return current.status() == RefundStatus.PENDING
                ? Optional.of(new LockedRefund(payment, current))
                : Optional.empty();
    }

    /**
     * Applies the resolution; empty when another path closed the refund first, and then nothing is written.
     */
    public Optional<Refund> apply(LockedRefund locked, RefundResolution resolution) {
        Refund updated = locked.refund().resolved(resolution, clock.instant());
        if (!refunds.updatePending(updated)) {
            return Optional.empty();
        }
        if (updated.status() == RefundStatus.SUCCEEDED) {
            credit(locked.payment(), updated);
        }
        return Optional.of(updated);
    }

    private void credit(Payment payment, Refund refund) {
        Payment credited = PaymentCalculator.refunded(payment, refund.amount(), refund.updatedAt());
        payments.updateRefunds(credited);
        journal.paymentRefunded(credited, refund);
    }

    private Refund require(String refundId) {
        return refunds.findById(refundId).orElseThrow(() -> BillingException.notFound(refundId));
    }
}
