package com.example.billing.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * Target state of a pending payment reported by the gateway: paid, failed or still pending.
 */
public record PaymentResolution(
        PaymentStatus status,
        String chargeId,
        String failureReason,
        Instant paidAt
) {

    private static final String DECLINED = "DECLINED:";
    private static final String GATEWAY_REJECTED = "GATEWAY_REJECTED:";
    private static final String NOT_CHARGED = "NOT_CHARGED";

    public static PaymentResolution paid(String chargeId, Instant paidAt) {
        return new PaymentResolution(PaymentStatus.SUCCEEDED, chargeId, null, paidAt);
    }

    public static PaymentResolution pending(String chargeId) {
        return new PaymentResolution(PaymentStatus.PENDING, chargeId, null, null);
    }

    public static PaymentResolution outcomeUnknown() {
        return new PaymentResolution(PaymentStatus.PENDING, null, null, null);
    }

    public static PaymentResolution declined(String chargeId, String declineCode) {
        String reason = DECLINED + Objects.requireNonNullElse(declineCode, "");
        return new PaymentResolution(PaymentStatus.FAILED, chargeId, reason, null);
    }

    public static PaymentResolution rejected(int httpStatus) {
        return new PaymentResolution(PaymentStatus.FAILED, null, GATEWAY_REJECTED + httpStatus, null);
    }

    public static PaymentResolution notCharged() {
        return new PaymentResolution(PaymentStatus.FAILED, null, NOT_CHARGED, null);
    }
}
