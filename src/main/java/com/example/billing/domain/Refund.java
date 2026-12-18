package com.example.billing.domain;

import java.time.Instant;

/**
 * Partial or full refund of a settled payment; {@code gatewayRefundId} and {@code failureReason} are absent until the
 * gateway reports them.
 */
public record Refund(
        String id,
        String paymentId,
        String idempotencyKey,
        Money amount,
        RefundStatus status,
        String gatewayRefundId,
        String failureReason,
        Instant createdAt,
        Instant updatedAt
) {

    public Refund resolved(RefundResolution resolution, Instant now) {
        return new Refund(id, paymentId, idempotencyKey, amount, resolution.status(), resolution.gatewayRefundId(),
                resolution.failureReason(), createdAt, now);
    }
}
