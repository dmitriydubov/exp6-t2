package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.example.billing.support.ApiClient.Reply;
import com.example.billing.support.GatewayStub;
import com.example.billing.support.GatewayStub.Recorded;
import com.example.billing.support.PaymentScenario.InvoiceRef;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Retries of the charge call against the gateway stub with a read timeout of 0.3 s.
 */
@Tag("risk-infra-errors")
@TestPropertySource(properties = "billing.gateway.read-timeout=PT0.3S")
class PaymentRetryIntegrationTest extends PaymentIntegrationSupport {

    @Test
    @DisplayName("AC-6: 503, затем 429, затем 201 SUCCEEDED — 3 вызова с одним ключом и телом, 201, attempts 3")
    void ac6RetriesAfterTransientStatuses() {
        InvoiceRef invoice = openInvoice();
        GATEWAY.script(GatewayStub.CHARGE, GatewayStub.Reply.of(503, ""), GatewayStub.Reply.of(429, ""));

        Reply paid = pay(invoice, "pay-1");

        assertEquals(List.of(201, "SUCCEEDED", "3"), List.of(paid.status(), paid.text("status"), paid.text("attempts")));
        assertSameCalls(3, paid.text("id"));
    }

    @Test
    @Tag("risk-time")
    @DisplayName("AC-6: первый ответ дольше read-timeout, второй 201 SUCCEEDED — 2 вызова, attempts 2")
    void ac6RetriesAfterReadTimeout() {
        InvoiceRef invoice = openInvoice();
        GATEWAY.script(GatewayStub.CHARGE, GatewayStub.CHARGE_SUCCEEDED.delayed(Duration.ofSeconds(1)));

        Reply paid = pay(invoice, "pay-1");

        assertEquals(List.of(201, "SUCCEEDED", "2"), List.of(paid.status(), paid.text("status"), paid.text("attempts")));
        assertSameCalls(2, paid.text("id"));
    }

    @Test
    @DisplayName("AC-7: заглушка всегда 503 — 3 вызова, 202 PENDING без chargeId и причины, счёт OPEN, outbox пуст")
    void ac7AlwaysUnavailable() {
        InvoiceRef invoice = openInvoice();
        GATEWAY.always(GatewayStub.CHARGE, GatewayStub.Reply.of(503, ""));

        Reply pending = pay(invoice, "pay-1");

        assertEquals(List.of(202, "PENDING", "3"),
                List.of(pending.status(), pending.text("status"), pending.text("attempts")));
        assertNull(pending.text("chargeId"));
        assertNull(pending.text("failureReason"));
        assertSameCalls(3, pending.text("id"));
        assertEquals("OPEN", api.get("/api/invoices/" + invoice.id()).text("status"));
        assertEquals(0, count("outbox_events"));
    }

    @Test
    @DisplayName("AC-7: заглушка всегда 500 и всегда дольше read-timeout — 3 вызова и 202 PENDING")
    void ac7ServerErrorsAndTimeouts() {
        GATEWAY.always(GatewayStub.CHARGE, GatewayStub.Reply.of(500, ""));
        Reply failing = pay(openInvoice(), "pay-1");
        GATEWAY.reset();
        GATEWAY.always(GatewayStub.CHARGE, GatewayStub.CHARGE_SUCCEEDED.delayed(Duration.ofSeconds(1)));
        Reply slow = pay(openInvoice(), "pay-1");

        assertEquals(List.of(202, "3"), List.of(failing.status(), failing.text("attempts")));
        assertEquals(List.of(202, "PENDING", "3"), List.of(slow.status(), slow.text("status"), slow.text("attempts")));
        assertEquals(3, GATEWAY.requests(GatewayStub.CHARGE).size());
    }

    private static void assertSameCalls(int expected, String paymentId) {
        List<Recorded> calls = GATEWAY.requests(GatewayStub.CHARGE);
        assertEquals(expected, calls.size());
        for (Recorded call : calls) {
            assertEquals(paymentId, call.header("Idempotency-Key"));
            assertEquals(calls.get(0).body(), call.body());
        }
    }
}
