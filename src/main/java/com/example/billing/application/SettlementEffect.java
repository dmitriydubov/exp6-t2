package com.example.billing.application;

import com.example.billing.domain.PaymentStatus;
import com.example.billing.domain.RefundStatus;

/**
 * What one reconciliation step did with a pending payment or refund.
 */
public enum SettlementEffect {
    SUCCEEDED,
    FAILED,
    STILL_PENDING,
    CLOSED_ELSEWHERE;

    public static SettlementEffect settled(PaymentStatus status) {
        return status == PaymentStatus.SUCCEEDED ? SUCCEEDED : FAILED;
    }

    public static SettlementEffect settled(RefundStatus status) {
        return status == RefundStatus.SUCCEEDED ? SUCCEEDED : FAILED;
    }

    public static SettlementEffect untouched(PaymentStatus status) {
        return status == PaymentStatus.PENDING ? STILL_PENDING : CLOSED_ELSEWHERE;
    }

    public static SettlementEffect untouched(RefundStatus status) {
        return status == RefundStatus.PENDING ? STILL_PENDING : CLOSED_ELSEWHERE;
    }
}
