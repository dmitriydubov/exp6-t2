package com.example.billing.domain;

import java.time.Instant;

/**
 * Part of a payment that changes after it is opened: refunds, status, gateway answer, calls made, last change.
 */
public record PaymentState(
        Money refundedAmount,
        PaymentStatus status,
        String chargeId,
        String failureReason,
        int attempts,
        Instant updatedAt
) {
}
