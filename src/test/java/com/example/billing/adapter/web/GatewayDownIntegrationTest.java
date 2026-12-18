package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.example.billing.support.ApiClient;
import com.example.billing.support.ApiClient.Reply;
import com.example.billing.support.PaymentScenario;
import com.example.billing.support.PaymentScenario.InvoiceRef;
import com.example.billing.support.TestClockConfiguration;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The gateway address points to a closed local port: every connection attempt is refused.
 */
@Tag("no-mutate")
@Tag("risk-infra-errors")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:payments-down;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                        + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
                "billing.gateway.initial-backoff=PT0.01S",
                "billing.payments.reconcile-interval=PT1H"
        }
)
@Import(TestClockConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GatewayDownIntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @DynamicPropertySource
    static void closedGateway(DynamicPropertyRegistry registry) {
        registry.add("billing.gateway.base-url", () -> "http://127.0.0.1:" + closedPort());
    }

    @Test
    @DisplayName("AC-7: адрес шлюза — закрытый порт — 202 PENDING, attempts 3, chargeId null, счёт OPEN, outbox пуст")
    void ac7ClosedPortLeavesPaymentPending() {
        ApiClient api = new ApiClient(port);
        InvoiceRef invoice = PaymentScenario.openInvoice(api);

        Reply pending = api.post(invoice.paymentsPath(), "{\"idempotencyKey\":\"pay-1\"}");

        assertEquals(List.of(202, "PENDING", "3"),
                List.of(pending.status(), pending.text("status"), pending.text("attempts")));
        assertNull(pending.text("chargeId"));
        assertNull(pending.text("failureReason"));
        assertEquals("OPEN", api.get("/api/invoices/" + invoice.id()).text("status"));
        assertEquals(0L, jdbc.sql("SELECT COUNT(*) FROM outbox_events").query(Long.class).single());
    }

    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
