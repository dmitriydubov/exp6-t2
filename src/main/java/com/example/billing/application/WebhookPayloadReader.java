package com.example.billing.application;

/**
 * Parses the raw webhook body; a body that is not a JSON object fails with {@code VALIDATION body}.
 */
public interface WebhookPayloadReader {

    WebhookPayload read(byte[] body);
}
