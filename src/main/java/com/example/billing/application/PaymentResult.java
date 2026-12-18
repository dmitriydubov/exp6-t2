package com.example.billing.application;

import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;

public record PaymentResult(
        Payment payment,
        boolean replayed
) {

    public WriteOutcome outcome() {
        if (replayed) {
            return WriteOutcome.REPLAYED;
        }
        return payment.status() == PaymentStatus.PENDING ? WriteOutcome.PENDING : WriteOutcome.COMPLETED;
    }
}
