package com.example.billing.application;

import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;

public record RefundResult(
        Refund refund,
        boolean replayed
) {

    public WriteOutcome outcome() {
        if (replayed) {
            return WriteOutcome.REPLAYED;
        }
        return refund.status() == RefundStatus.PENDING ? WriteOutcome.PENDING : WriteOutcome.COMPLETED;
    }
}
