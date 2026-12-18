package com.example.billing.config;

import com.example.billing.adapter.gateway.GatewayHttpClients;
import com.example.billing.adapter.gateway.GatewayResponseParser;
import com.example.billing.adapter.gateway.JacksonWebhookPayloadReader;
import com.example.billing.adapter.gateway.RestClientPaymentGateway;
import com.example.billing.adapter.gateway.ThreadSleepPause;
import com.example.billing.application.GatewayRetry;
import com.example.billing.application.PaymentGateway;
import com.example.billing.application.RetrySettings;
import com.example.billing.application.WebhookPayloadReader;
import com.example.billing.application.WebhookSignatureVerifier;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires the HTTP client of the payment gateway, retries of gateway calls and the webhook signature check.
 */
@Configuration
@EnableConfigurationProperties(GatewayProperties.class)
public class GatewayConfiguration {

    private final GatewayProperties gateway;

    public GatewayConfiguration(GatewayProperties gateway) {
        this.gateway = gateway;
    }

    @Bean
    public PaymentGateway paymentGateway() {
        JsonMapper json = JsonMapper.builder().build();
        return new RestClientPaymentGateway(
                GatewayHttpClients.create(gateway.baseUrl(), gateway.connectTimeout(), gateway.readTimeout()),
                new GatewayResponseParser(json),
                json,
                gateway.currency()
        );
    }

    @Bean
    public GatewayRetry gatewayRetry() {
        return new GatewayRetry(new RetrySettings(gateway.maxAttempts(), gateway.initialBackoff()), new ThreadSleepPause());
    }

    @Bean
    public WebhookPayloadReader webhookPayloadReader() {
        return new JacksonWebhookPayloadReader(JsonMapper.builder().build());
    }

    @Bean
    public WebhookSignatureVerifier webhookSignatureVerifier(Clock clock) {
        return new WebhookSignatureVerifier(gateway.webhookSecret(), gateway.signatureTolerance(), clock);
    }
}
