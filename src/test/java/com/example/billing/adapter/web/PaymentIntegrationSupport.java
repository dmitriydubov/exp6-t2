package com.example.billing.adapter.web;

import com.example.billing.application.WebhookSigner;
import com.example.billing.support.ApiClient;
import com.example.billing.support.GatewayStub;
import com.example.billing.support.MutableClock;
import com.example.billing.support.PaymentScenario;
import com.example.billing.support.PaymentScenario.InvoiceRef;
import com.example.billing.support.TestClockConfiguration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Running service over its own in-memory database, the gateway stub and the test clock at T0; every test starts with
 * empty tables. Contexts are closed after their class so that background jobs of one class never touch another.
 */
@Tag("no-mutate")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:payments-it;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                        + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
                "billing.gateway.initial-backoff=PT0.01S",
                "billing.payments.reconcile-interval=PT1H"
        }
)
@Import(TestClockConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
abstract class PaymentIntegrationSupport {

    static final GatewayStub GATEWAY = GatewayStub.start();
    static final Instant T0 = TestClockConfiguration.T0;
    static final long T0_SECONDS = WebhookSigner.T0_SECONDS;
    static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> TABLES = List.of("refunds", "payments", "outbox_events",
            "payment_gateway_events", "invoice_lines", "invoices", "usage_records", "subscriptions", "accounts",
            "plans", "audit_events");

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MutableClock clock;

    ApiClient api;

    @DynamicPropertySource
    static void gateway(DynamicPropertyRegistry registry) {
        registry.add("billing.gateway.base-url", GATEWAY::baseUrl);
    }

    @BeforeEach
    void resetState() {
        GATEWAY.reset();
        clock.set(T0);
        TABLES.forEach(table -> jdbc.sql("DELETE FROM " + table).update());
        api = new ApiClient(port);
    }

    InvoiceRef openInvoice() {
        return PaymentScenario.openInvoice(api);
    }

    ApiClient.Reply pay(InvoiceRef invoice, String key) {
        return api.post(invoice.paymentsPath(), "{\"idempotencyKey\":\"" + key + "\"}");
    }

    ApiClient.Reply refund(String paymentId, String key, String amount) {
        return api.post("/api/payments/" + paymentId + "/refunds",
                "{\"idempotencyKey\":\"" + key + "\",\"amount\":\"" + amount + "\"}");
    }

    /** A payment left PENDING by exhausted retries at the current clock. */
    String pendingPayment(InvoiceRef invoice, String key) {
        GATEWAY.always(GatewayStub.CHARGE, GatewayStub.Reply.of(503, ""));
        ApiClient.Reply reply = pay(invoice, key);
        GATEWAY.always(GatewayStub.CHARGE, GatewayStub.CHARGE_SUCCEEDED);
        return reply.text("id");
    }

    ApiClient.Reply deliver(String body, long timestamp) {
        return api.webhook(body, WebhookSigner.header(timestamp, body));
    }

    List<Map<String, Object>> outbox() {
        return jdbc.sql("SELECT id, seq, aggregate_type, aggregate_id, event_type, payload, created_at, published_at "
                + "FROM outbox_events ORDER BY seq").query().listOfRows();
    }

    List<Map<String, Object>> outbox(String eventType) {
        return outbox().stream().filter(row -> eventType.equals(row.get("event_type"))).toList();
    }

    JsonNode payloadOf(Map<String, Object> row) {
        return JSON.readTree((String) row.get("payload"));
    }

    List<String> auditTypes(String entityType, String entityId) {
        return jdbc.sql("SELECT event_type FROM audit_events WHERE entity_type = :type AND entity_id = :id ORDER BY seq")
                .param("type", entityType).param("id", entityId).query(String.class).list();
    }

    long count(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }
}
