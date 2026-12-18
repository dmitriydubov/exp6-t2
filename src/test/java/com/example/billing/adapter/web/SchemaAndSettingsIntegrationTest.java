package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.application.WebhookSigner;
import com.example.billing.support.ApiClient.Reply;
import com.example.billing.support.GatewayStub;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Flyway migrations of the schema and the payment settings: defaults of application.properties and overrides.
 */
@TestPropertySource(properties = {
        "billing.gateway.max-attempts=1",
        "billing.gateway.signature-tolerance=PT1M",
        "billing.gateway.read-timeout=PT0.3S"
})
class SchemaAndSettingsIntegrationTest extends PaymentIntegrationSupport {

    private static final String BASELINE_SHA256 = "3290521059f56dc874ea0d44d85027f6cd0d943bbb8fc932dd24be8bad0145e7";

    @Test
    @Tag("risk-storage")
    @DisplayName("AC-32: после старта в flyway_schema_history версии 1 и 2 успешны; schema.sql нет; V1 — прежняя схема")
    void ac32FlywayOwnsTheSchema() throws IOException, NoSuchAlgorithmException {
        List<List<Object>> versions = jdbc.sql("SELECT version, success FROM flyway_schema_history "
                + "WHERE version IS NOT NULL ORDER BY installed_rank").query().listOfRows().stream()
                .map(row -> List.of(row.get("version"), row.get("success"))).toList();

        assertEquals(List.of(List.of("1", true), List.of("2", true)), versions);
        assertNull(getClass().getClassLoader().getResource("schema.sql"));
        assertFalse(Files.exists(Path.of("src/main/resources/schema.sql")));
        byte[] baseline = Files.readAllBytes(Path.of("src/main/resources/db/migration/V1__baseline.sql"));
        assertEquals(BASELINE_SHA256, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(baseline)));
        assertEquals("never", applicationProperties().getProperty("spring.sql.init.mode"));
    }

    @Test
    @Tag("risk-time")
    @DisplayName("AC-33: application.properties — 10 свойств ТЗ с умолчаниями, интервал публикации и секрет из переменной")
    void ac33DefaultsInApplicationProperties() throws IOException {
        Properties properties = applicationProperties();
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("billing.gateway.base-url", "http://localhost:8099");
        expected.put("billing.gateway.connect-timeout", "PT1S");
        expected.put("billing.gateway.read-timeout", "PT2S");
        expected.put("billing.gateway.max-attempts", "3");
        expected.put("billing.gateway.initial-backoff", "PT0.2S");
        expected.put("billing.gateway.currency", "USD");
        expected.put("billing.gateway.webhook-secret", "${BILLING_GATEWAY_WEBHOOK_SECRET:local-dev-secret}");
        expected.put("billing.gateway.signature-tolerance", "PT5M");
        expected.put("billing.payments.stuck-after", "PT15M");
        expected.put("billing.payments.reconcile-interval", "PT1M");
        expected.put("billing.outbox.publish-interval", "PT1S");

        expected.forEach((key, value) -> assertEquals(value, properties.getProperty(key), key));
    }

    @Test
    @Tag("risk-time")
    @Tag("risk-infra-errors")
    @DisplayName("AC-33: max-attempts 1 — один вызов; read-timeout PT0.3S — временная ошибка примерно через 0,3 с")
    void ac33OverriddenRetrySettings() {
        GATEWAY.always(GatewayStub.CHARGE, GatewayStub.Reply.of(503, ""));
        Reply unavailable = pay(openInvoice(), "pay-1");
        GATEWAY.always(GatewayStub.CHARGE, GatewayStub.CHARGE_SUCCEEDED.delayed(Duration.ofSeconds(1)));
        Reply slow = pay(openInvoice(), "pay-1");

        assertEquals(List.of(202, "1"), List.of(unavailable.status(), unavailable.text("attempts")));
        assertEquals(List.of(202, "1"), List.of(slow.status(), slow.text("attempts")));
        assertEquals(2, GATEWAY.requests(GatewayStub.CHARGE).size());
        assertTrue(slow.elapsed().compareTo(Duration.ofMillis(300)) >= 0, slow.elapsed()::toString);
        assertTrue(slow.elapsed().compareTo(Duration.ofMillis(900)) < 0, slow.elapsed()::toString);
    }

    @Test
    @Tag("risk-time")
    @DisplayName("AC-33: signature-tolerance PT1M — t = T0 − 61 с даёт STALE_SIGNATURE, T0 − 60 с принимается")
    void ac33OverriddenSignatureTolerance() {
        String body = WebhookSigner.event("evt_1", "charge.succeeded", "ch_1", "unknown-1");

        Reply stale = deliver(body, T0_SECONDS - 61);
        Reply accepted = deliver(body, T0_SECONDS - 60);

        assertEquals("401 STALE_SIGNATURE t", stale.status() + " " + stale.error());
        assertEquals("UNKNOWN_PAYMENT", accepted.text("outcome"));
    }

    private static Properties applicationProperties() throws IOException {
        Properties properties = new Properties();
        try (InputStream in = SchemaAndSettingsIntegrationTest.class.getClassLoader()
                .getResourceAsStream("application.properties")) {
            properties.load(in);
        }
        return properties;
    }
}
