package com.example.billing.application;

/**
 * Webhook body fields as the gateway sent them, before validation.
 */
public record WebhookPayload(
        String eventId,
        String type,
        String chargeId,
        String merchantReference,
        String occurredAt,
        String declineCode
) {
}
