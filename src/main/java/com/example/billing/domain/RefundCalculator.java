package com.example.billing.domain;

import java.time.Instant;

/**
 * Opens refunds in the PENDING state.
 */
public final class RefundCalculator {

    private RefundCalculator() {
    }

    public static Refund open(String id, RefundDraft draft, Instant now) {
        return new Refund(id, draft.paymentId(), draft.idempotencyKey(), draft.amount(), RefundStatus.PENDING,
                null, null, now, now);
    }
}
