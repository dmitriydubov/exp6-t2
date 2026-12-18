package com.example.billing.application;

import com.example.billing.domain.GatewayEvent;
import com.example.billing.domain.PaymentResolution;
import com.example.billing.domain.PaymentStatus;
import java.time.Instant;
import java.util.Optional;

/**
 * Turns charge replies, status lookups and webhook events of the gateway into payment resolutions.
 */
public final class ChargeResolutions {

    private ChargeResolutions() {
    }

    public static PaymentResolution ofCharge(GatewayReply<ChargeReply> reply, Instant now) {
        return switch (reply.outcome()) {
            case ANSWERED -> ofAnswer(reply.body(), now);
            case REJECTED -> PaymentResolution.rejected(reply.httpStatus());
            case NOT_FOUND, UNAVAILABLE -> PaymentResolution.outcomeUnknown();
        };
    }

    /**
     * Resolution of a status lookup; empty when the payment stays as it is.
     */
    public static Optional<PaymentResolution> ofLookup(GatewayReply<ChargeReply> reply, Instant now) {
        return switch (reply.outcome()) {
            case ANSWERED -> Optional.of(ofAnswer(reply.body(), now))
                    .filter(resolution -> resolution.status() != PaymentStatus.PENDING);
            case NOT_FOUND -> Optional.of(PaymentResolution.notCharged());
            case REJECTED, UNAVAILABLE -> Optional.empty();
        };
    }

    public static PaymentResolution ofEvent(GatewayEvent event) {
        return switch (event.type()) {
            case CHARGE_SUCCEEDED -> PaymentResolution.paid(event.chargeId(), event.occurredAt());
            case CHARGE_DECLINED -> PaymentResolution.declined(event.chargeId(), event.declineCode());
        };
    }

    private static PaymentResolution ofAnswer(ChargeReply body, Instant now) {
        return switch (body.status()) {
            case SUCCEEDED -> PaymentResolution.paid(body.chargeId(), now);
            case PENDING -> PaymentResolution.pending(body.chargeId());
            case DECLINED -> PaymentResolution.declined(body.chargeId(), body.declineCode());
        };
    }
}
