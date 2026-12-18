package com.example.billing.application;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Pause that records the requested delays instead of waiting; it can simulate an interruption.
 */
public final class RecordingPause implements RetryPause {

    public final List<Duration> delays = new ArrayList<>();
    private boolean interrupted;

    @Override
    public boolean pause(Duration delay) {
        delays.add(delay);
        return !interrupted;
    }

    public void interruptNext() {
        this.interrupted = true;
    }
}
