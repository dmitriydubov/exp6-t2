package com.example.billing.application;

/**
 * Charge body of the gateway; {@code declineCode} is absent unless the charge was declined with a code.
 */
public record ChargeReply(
        String chargeId,
        GatewayChargeStatus status,
        String declineCode
) {
}
