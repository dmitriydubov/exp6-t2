package com.example.billing.domain;

import java.time.Instant;

/**
 * Validated webhook notification of the gateway about a charge; {@code declineCode} is absent for successes.
 */
public record GatewayEvent(
        String eventId,
        GatewayEventType type,
        String chargeId,
        String merchantReference,
        Instant occurredAt,
        String declineCode
) {
}
