package com.example.billing.application;

public record RefundReply(
        String refundId,
        GatewayRefundStatus status
) {
}
