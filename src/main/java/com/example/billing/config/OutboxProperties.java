package com.example.billing.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Interval of the background publication of outbox events.
 */
@ConfigurationProperties("billing.outbox")
public record OutboxProperties(
        Duration publishInterval
) {
}
