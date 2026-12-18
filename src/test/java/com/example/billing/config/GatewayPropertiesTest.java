package com.example.billing.config;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class GatewayPropertiesTest {

    @Test
    @DisplayName("AC-41: строковое представление настроек шлюза не содержит секрет вебхука")
    void ac41SecretNotInToString() {
        GatewayProperties properties = new GatewayProperties("http://localhost:8099", Duration.ofSeconds(1),
                Duration.ofSeconds(2), 3, Duration.ofMillis(200), "USD", "s3cr3t-value", Duration.ofMinutes(5));

        String text = properties.toString();

        assertFalse(text.contains("s3cr3t-value"), text);
        assertTrue(text.contains("baseUrl=http://localhost:8099"), text);
    }
}
