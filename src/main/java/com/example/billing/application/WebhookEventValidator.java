package com.example.billing.application;

import com.example.billing.domain.GatewayEvent;
import com.example.billing.domain.GatewayEventType;
import java.time.Instant;
import java.util.Optional;

/**
 * Validates webhook fields in the order eventId, type, chargeId, merchantReference, occurredAt, declineCode; an empty
 * string counts as an absent field.
 */
public final class WebhookEventValidator {

    private WebhookEventValidator() {
    }

    public static GatewayEvent validate(WebhookPayload payload) {
        String eventId = InputValidator.requireText(payload.eventId(), "eventId");
        GatewayEventType type = requireType(payload.type());
        String chargeId = InputValidator.requireText(payload.chargeId(), "chargeId");
        String merchantReference = InputValidator.requireText(payload.merchantReference(), "merchantReference");
        Instant occurredAt = ScalarValidator.requireInstant(payload.occurredAt(), "occurredAt");
        Optional<String> declineCode = optionalText(payload.declineCode(), "declineCode");
        return new GatewayEvent(eventId, type, chargeId, merchantReference, occurredAt, declineCode.orElse(null));
    }

    private static GatewayEventType requireType(String raw) {
        String wireName = InputValidator.requireText(raw, "type");
        return GatewayEventType.fromWireName(wireName).orElseThrow(() -> BillingException.invalid("type"));
    }

    private static Optional<String> optionalText(String raw, String field) {
        return Optional.ofNullable(raw)
                .filter(value -> !value.isBlank())
                .map(value -> InputValidator.requireText(value, field));
    }
}
