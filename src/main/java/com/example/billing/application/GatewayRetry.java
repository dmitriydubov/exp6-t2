package com.example.billing.application;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * Repeats a gateway call after transient failures with exponential backoff, up to the configured number of calls.
 */
public record GatewayRetry(RetrySettings settings, RetryPause pause) {

    public <T> Attempted<T> call(Supplier<GatewayReply<T>> gatewayCall) {
        Attempted<T> last = new Attempted<>(gatewayCall.get(), 1);
        while (canRetry(last) && pause.pause(backoffAfter(last.attempts()))) {
            last = new Attempted<>(gatewayCall.get(), last.attempts() + 1);
        }
        return last;
    }

    private boolean canRetry(Attempted<?> last) {
        return last.reply().isTransient() && last.attempts() < settings.maxAttempts();
    }

    private Duration backoffAfter(int callsMade) {
        return settings.initialBackoff().multipliedBy(1L << (callsMade - 1));
    }
}
