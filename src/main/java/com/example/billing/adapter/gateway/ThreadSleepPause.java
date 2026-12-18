package com.example.billing.adapter.gateway;

import com.example.billing.application.RetryPause;
import java.time.Duration;

/**
 * Pause between gateway calls on the calling thread; an interruption keeps the interrupt flag and stops retries.
 */
public class ThreadSleepPause implements RetryPause {

    @Override
    public boolean pause(Duration delay) {
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
