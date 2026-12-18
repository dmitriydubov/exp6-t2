package com.example.billing.application;

import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Asks the gateway about payments and then refunds left PENDING longer than the threshold, one status call per
 * record outside any transaction, and records each answer in its own short transaction.
 */
public record ReconciliationService(
        PaymentRepository payments,
        RefundRepository refunds,
        PaymentLedger paymentLedger,
        RefundLedger refundLedger,
        PaymentGateway gateway,
        Clock clock,
        Duration stuckAfter
) {

    private static final int BATCH_SIZE = 100;

    public ReconcileReport reconcile() {
        Instant cutoff = clock.instant().minus(stuckAfter);
        List<SettlementEffect> effects = new ArrayList<>();
        for (Payment payment : payments.findPendingCreatedUpTo(cutoff, BATCH_SIZE)) {
            effects.add(paymentLedger.recordLookup(payment.id(), gateway.findCharge(payment.id())));
        }
        for (Refund refund : refunds.findPendingCreatedUpTo(cutoff, BATCH_SIZE)) {
            effects.add(refundLedger.recordLookup(refund.id(), gateway.findRefund(refund.id())));
        }
        return ReconcileReport.of(effects);
    }
}
