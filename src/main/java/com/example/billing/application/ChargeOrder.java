package com.example.billing.application;

import com.example.billing.domain.Money;

/**
 * Charge of a payment sent to the gateway; the payment id is both the merchant reference and the idempotency key.
 */
public record ChargeOrder(
        String paymentId,
        String invoiceId,
        Money amount
) {
}
