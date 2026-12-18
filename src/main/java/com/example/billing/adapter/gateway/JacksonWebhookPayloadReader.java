package com.example.billing.adapter.gateway;

import com.example.billing.application.BillingException;
import com.example.billing.application.WebhookPayload;
import com.example.billing.application.WebhookPayloadReader;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the webhook body as a JSON object; unknown fields are ignored.
 */
public class JacksonWebhookPayloadReader implements WebhookPayloadReader {

    private final JsonMapper json;

    public JacksonWebhookPayloadReader(JsonMapper json) {
        this.json = json;
    }

    @Override
    public WebhookPayload read(byte[] body) {
        try {
            return Optional.ofNullable(json.readValue(body, WebhookPayload.class))
                    .orElseThrow(() -> BillingException.invalid("body"));
        } catch (JacksonException ex) {
            throw BillingException.invalid("body", ex);
        }
    }
}
