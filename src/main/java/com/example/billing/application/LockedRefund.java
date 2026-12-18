package com.example.billing.application;

import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;

/**
 * Pending refund read while the row lock of its payment is held by the current transaction.
 */
public record LockedRefund(
        Payment payment,
        Refund refund
) {
}
