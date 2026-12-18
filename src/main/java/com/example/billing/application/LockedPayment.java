package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.Payment;

/**
 * Pending payment read while the row lock of its invoice is held by the current transaction.
 */
public record LockedPayment(
        Invoice invoice,
        Payment payment
) {

    public LockedPayment withPayment(Payment changed) {
        return new LockedPayment(invoice, changed);
    }
}
