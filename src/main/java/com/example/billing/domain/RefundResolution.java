package com.example.billing.domain;

/**
 * Final state of a pending refund reported by the gateway.
 */
public record RefundResolution(
        RefundStatus status,
        String gatewayRefundId,
        String failureReason
) {

    private static final String FAILED = "FAILED";
    private static final String GATEWAY_REJECTED = "GATEWAY_REJECTED:";
    private static final String NOT_REFUNDED = "NOT_REFUNDED";

    public static RefundResolution succeeded(String gatewayRefundId) {
        return new RefundResolution(RefundStatus.SUCCEEDED, gatewayRefundId, null);
    }

    public static RefundResolution failed(String gatewayRefundId) {
        return new RefundResolution(RefundStatus.FAILED, gatewayRefundId, FAILED);
    }

    public static RefundResolution rejected(int httpStatus) {
        return new RefundResolution(RefundStatus.FAILED, null, GATEWAY_REJECTED + httpStatus);
    }

    public static RefundResolution notRefunded() {
        return new RefundResolution(RefundStatus.FAILED, null, NOT_REFUNDED);
    }
}
