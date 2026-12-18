package com.example.billing.application;

import com.example.billing.domain.Money;

/**
 * Refund sent to the gateway; the refund id is both the merchant reference and the idempotency key.
 */
public record RefundOrder(
        String refundId,
        String chargeId,
        Money amount
) {
}
