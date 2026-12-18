package com.example.billing.application;

import com.example.billing.domain.GatewayEvent;
import java.util.Objects;

/**
 * Accepts a gateway webhook: the signature is verified over the raw body before the body is parsed.
 */
public record WebhookService(
        WebhookSignatureVerifier verifier,
        WebhookPayloadReader reader,
        PaymentLedger ledger
) {

    public WebhookResult receive(String signatureHeader, byte[] body) {
        byte[] rawBody = Objects.requireNonNullElseGet(body, () -> new byte[0]);
        verifier.verify(signatureHeader, rawBody);
        GatewayEvent event = WebhookEventValidator.validate(reader.read(rawBody));
        return new WebhookResult(event.eventId(), ledger.applyEvent(event));
    }
}
