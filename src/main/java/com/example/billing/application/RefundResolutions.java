package com.example.billing.application;

import com.example.billing.domain.RefundResolution;
import java.util.Optional;

/**
 * Turns refund replies and status lookups of the gateway into refund resolutions; empty means no change.
 */
public final class RefundResolutions {

    private RefundResolutions() {
    }

    public static Optional<RefundResolution> ofRefund(GatewayReply<RefundReply> reply) {
        return switch (reply.outcome()) {
            case ANSWERED -> Optional.of(ofAnswer(reply.body()));
            case REJECTED -> Optional.of(RefundResolution.rejected(reply.httpStatus()));
            case NOT_FOUND, UNAVAILABLE -> Optional.empty();
        };
    }

    public static Optional<RefundResolution> ofLookup(GatewayReply<RefundReply> reply) {
        return switch (reply.outcome()) {
            case ANSWERED -> Optional.of(ofAnswer(reply.body()));
            case NOT_FOUND -> Optional.of(RefundResolution.notRefunded());
            case REJECTED, UNAVAILABLE -> Optional.empty();
        };
    }

    private static RefundResolution ofAnswer(RefundReply body) {
        return switch (body.status()) {
            case SUCCEEDED -> RefundResolution.succeeded(body.refundId());
            case FAILED -> RefundResolution.failed(body.refundId());
        };
    }
}
