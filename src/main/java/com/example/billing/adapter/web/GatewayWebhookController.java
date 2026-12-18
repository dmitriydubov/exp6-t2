package com.example.billing.adapter.web;

import com.example.billing.adapter.web.PaymentApiViews.WebhookAckView;
import com.example.billing.application.WebhookService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoint for charge notifications of the payment gateway; the body is taken as raw bytes so that the
 * signature is checked before any parsing.
 */
@RestController
public class GatewayWebhookController {

    private final WebhookService webhooks;

    public GatewayWebhookController(WebhookService webhooks) {
        this.webhooks = webhooks;
    }

    @PostMapping("/api/payment-gateway/webhooks")
    public WebhookAckView receive(
            @RequestHeader(name = "Gateway-Signature", required = false) String signature,
            @RequestBody(required = false) byte[] body
    ) {
        return PaymentViewMapper.toAckView(webhooks.receive(signature, body));
    }
}
