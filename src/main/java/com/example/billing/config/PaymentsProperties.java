package com.example.billing.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Reconciliation of stuck payments and refunds: the age that makes a PENDING record stuck and the run interval.
 */
@ConfigurationProperties("billing.payments")
public record PaymentsProperties(
        Duration stuckAfter,
        Duration reconcileInterval
) {
}
