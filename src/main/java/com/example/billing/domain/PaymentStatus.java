package com.example.billing.domain;

/**
 * Lifecycle of a gateway payment: PENDING until the gateway answers, then settled or refunded.
 */
public enum PaymentStatus {
    PENDING,
    SUCCEEDED,
    FAILED,
    PARTIALLY_REFUNDED,
    REFUNDED;

    public boolean isRefundable() {
        return this == SUCCEEDED || this == PARTIALLY_REFUNDED;
    }
}
