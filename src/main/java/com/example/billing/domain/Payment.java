package com.example.billing.domain;

import java.time.Instant;

/**
 * Charge of the full invoice total through the payment gateway; {@code chargeId} and {@code failureReason} are absent
 * until the gateway reports them.
 */
public record Payment(
        String id,
        String invoiceId,
        String accountId,
        String idempotencyKey,
        Money amount,
        Money refundedAmount,
        PaymentStatus status,
        String chargeId,
        String failureReason,
        int attempts,
        Instant createdAt,
        Instant updatedAt
) {

    public Payment with(PaymentState state) {
        return new Payment(id, invoiceId, accountId, idempotencyKey, amount, state.refundedAmount(), state.status(),
                state.chargeId(), state.failureReason(), state.attempts(), createdAt, state.updatedAt());
    }
}
