package com.example.billing.domain;

/**
 * Validated refund request of a payment before it is stored.
 */
public record RefundDraft(
        String paymentId,
        String idempotencyKey,
        Money amount
) {
}
