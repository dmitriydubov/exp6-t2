package com.example.billing.application;

import java.time.Duration;

/**
 * Wait between gateway calls; {@code false} means the wait was interrupted and retries must stop.
 */
public interface RetryPause {

    boolean pause(Duration delay);
}
