package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class GatewayRetryTest {

    @Test
    @Tag("risk-time")
    @DisplayName("AC-8: умолчания — паузы PT0.2S и PT0.4S перед вторым и третьим вызовом, часы не двигаются")
    void ac8DefaultBackoffDoubles() {
        RecordingPause pause = new RecordingPause();
        AtomicInteger calls = new AtomicInteger();
        GatewayRetry retry = new GatewayRetry(new RetrySettings(3, Duration.ofMillis(200)), pause);

        Attempted<String> attempted = retry.call(() -> {
            calls.incrementAndGet();
            return GatewayReply.unavailable();
        });

        assertEquals(List.of(Duration.parse("PT0.2S"), Duration.parse("PT0.4S")), pause.delays);
        assertEquals(3, calls.get());
        assertEquals(3, attempted.attempts());
        assertTrue(attempted.reply().isTransient());
    }

    @Test
    @Tag("risk-time")
    @DisplayName("AC-8: max-attempts 5 и initial-backoff PT0.1S — паузы 0.1, 0.2, 0.4, 0.8 с")
    void ac8CustomBackoff() {
        RecordingPause pause = new RecordingPause();
        GatewayRetry retry = new GatewayRetry(new RetrySettings(5, Duration.ofMillis(100)), pause);

        Attempted<String> attempted = retry.call(GatewayReply::unavailable);

        assertEquals(List.of(Duration.parse("PT0.1S"), Duration.parse("PT0.2S"), Duration.parse("PT0.4S"),
                Duration.parse("PT0.8S")), pause.delays);
        assertEquals(5, attempted.attempts());
    }

    @Test
    @DisplayName("AC-8: после ответа или отказа 400/409/422 пауз и вызовов больше нет")
    void ac8StopsOnAnswerOrRejection() {
        RecordingPause pause = new RecordingPause();
        GatewayRetry retry = new GatewayRetry(new RetrySettings(5, Duration.ofMillis(100)), pause);
        Deque<GatewayReply<String>> replies = new ArrayDeque<>(List.of(
                GatewayReply.unavailable(), GatewayReply.answered("ok"), GatewayReply.unavailable()));

        Attempted<String> answered = retry.call(replies::poll);

        assertEquals(2, answered.attempts());
        assertEquals("ok", answered.reply().body());
        assertEquals(List.of(Duration.parse("PT0.1S")), pause.delays);

        Attempted<String> rejected = retry.call(() -> GatewayReply.rejected(409));

        assertEquals(1, rejected.attempts());
        assertEquals(409, rejected.reply().httpStatus());
        assertEquals(1, pause.delays.size());
    }

    @Test
    @DisplayName("AC-8: прерванная пауза прекращает повторы, исход неизвестен")
    void ac8InterruptedPauseStopsRetries() {
        RecordingPause pause = new RecordingPause();
        pause.interruptNext();
        AtomicInteger calls = new AtomicInteger();
        GatewayRetry retry = new GatewayRetry(new RetrySettings(3, Duration.ofMillis(200)), pause);

        Attempted<String> attempted = retry.call(() -> {
            calls.incrementAndGet();
            return GatewayReply.unavailable();
        });

        assertEquals(1, calls.get());
        assertEquals(1, attempted.attempts());
        assertTrue(attempted.reply().isTransient());
    }
}
