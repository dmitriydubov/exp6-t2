package com.example.billing.application;

import java.time.Duration;

/**
 * Gateway calls per operation and the pause before the second call; each next pause doubles.
 */
public record RetrySettings(
        int maxAttempts,
        Duration initialBackoff
) {
}
