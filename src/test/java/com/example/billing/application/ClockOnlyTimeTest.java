package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class ClockOnlyTimeTest {

    @Test
    @Tag("risk-time")
    @DisplayName("AC-39: в основном коде нет Instant.now() и System.currentTimeMillis()")
    void ac39NoSystemTimeInProductionCode() throws IOException {
        try (Stream<Path> sources = Files.walk(Path.of("src/main/java"))) {
            List<Path> offenders = sources.filter(path -> path.toString().endsWith(".java"))
                    .filter(ClockOnlyTimeTest::readsSystemTime)
                    .toList();
            assertEquals(List.of(), offenders);
        }
    }

    private static boolean readsSystemTime(Path source) {
        try {
            String text = Files.readString(source);
            return text.contains("Instant.now(") || text.contains("System.currentTimeMillis(");
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
