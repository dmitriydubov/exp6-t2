package com.example.billing.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the payment gateway: HTTP client, retries of one operation, currency and webhook signature. The
 * webhook secret never appears in {@link #toString()}.
 */
@ConfigurationProperties("billing.gateway")
public record GatewayProperties(
        String baseUrl,
        Duration connectTimeout,
        Duration readTimeout,
        int maxAttempts,
        Duration initialBackoff,
        String currency,
        String webhookSecret,
        Duration signatureTolerance
) {

    @Override
    public String toString() {
        return "GatewayProperties[baseUrl=" + baseUrl + ", connectTimeout=" + connectTimeout
                + ", readTimeout=" + readTimeout + ", maxAttempts=" + maxAttempts + ", initialBackoff=" + initialBackoff
                + ", currency=" + currency + ", signatureTolerance=" + signatureTolerance + "]";
    }
}
