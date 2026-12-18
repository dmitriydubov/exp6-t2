package com.example.billing.adapter.gateway;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ThreadSleepPauseTest {

    @Test
    @DisplayName("AC-8: пауза ждёт заданное время и сообщает, что повторы можно продолжать")
    void ac8PauseWaits() {
        long started = System.nanoTime();

        boolean completed = new ThreadSleepPause().pause(Duration.ofMillis(60));

        assertTrue(completed);
        assertTrue(System.nanoTime() - started >= Duration.ofMillis(60).toNanos());
    }

    @Test
    @DisplayName("AC-8: прерванная пауза восстанавливает флаг прерывания и останавливает повторы")
    void ac8InterruptedPauseKeepsFlag() {
        Thread.currentThread().interrupt();
        try {
            boolean completed = new ThreadSleepPause().pause(Duration.ofSeconds(5));

            assertFalse(completed);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }
}
