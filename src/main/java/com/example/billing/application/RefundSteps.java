package com.example.billing.application;

import com.example.billing.domain.Money;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentCalculator;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundCalculator;
import com.example.billing.domain.RefundDraft;
import com.example.billing.domain.RefundResolution;
import java.time.Clock;
import java.util.Optional;

/**
 * Write steps of a refund around gateway calls: opening it as PENDING within the refundable balance of the payment
 * and recording the outcome of a refund call or a status lookup. Each step runs in the transaction
 * {@link RefundLedger} opens; none calls the gateway.
 */
public record RefundSteps(
        RefundRepository refunds,
        RefundSettler settler,
        IdGenerator ids,
        Clock clock
) {

    public RefundResult open(RefundDraft draft) {
        Payment payment = settler.lockPayment(draft.paymentId());
        Optional<Refund> existing = refunds.findByIdempotencyKey(payment.id(), draft.idempotencyKey());
        if (existing.isPresent()) {
            return replay(existing.get(), draft.amount());
        }
        requireRefundable(payment, draft.amount());
        Refund created = RefundCalculator.open(ids.nextId(), draft, clock.instant());
        refunds.insert(created);
        return new RefundResult(created, false);
    }

    public Refund recordRefund(String refundId, GatewayReply<RefundReply> reply) {
        return RefundResolutions.ofRefund(reply)
                .flatMap(resolution -> settle(refundId, resolution))
                .orElseGet(() -> require(refundId));
    }

    public SettlementEffect recordLookup(String refundId, GatewayReply<RefundReply> reply) {
        return RefundResolutions.ofLookup(reply)
                .flatMap(resolution -> settle(refundId, resolution))
                .map(settled -> SettlementEffect.settled(settled.status()))
                .orElseGet(() -> SettlementEffect.untouched(require(refundId).status()));
    }

    private Optional<Refund> settle(String refundId, RefundResolution resolution) {
        return settler.lockPending(refundId).flatMap(locked -> settler.apply(locked, resolution));
    }

    private static RefundResult replay(Refund existing, Money amount) {
        if (!existing.amount().equals(amount)) {
            throw BillingException.conflict("IDEMPOTENCY_CONFLICT", existing.idempotencyKey());
        }
        return new RefundResult(existing, true);
    }

    private void requireRefundable(Payment payment, Money amount) {
        if (!payment.status().isRefundable()) {
            throw BillingException.unprocessable("PAYMENT_NOT_REFUNDABLE", payment.status().name());
        }
        Money balance = PaymentCalculator.refundableBalance(payment, refunds.sumPending(payment.id()));
        if (amount.compareTo(balance) > 0) {
            throw BillingException.unprocessable("REFUND_EXCEEDS_PAYMENT", balance.toString());
        }
    }

    private Refund require(String refundId) {
        return refunds.findById(refundId).orElseThrow(() -> BillingException.notFound(refundId));
    }
}
