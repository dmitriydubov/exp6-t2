package com.example.billing.adapter.web;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.billing.support.GatewayStub;
import com.example.billing.support.PaymentScenario.InvoiceRef;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Background reconciliation every 0.2 s with a stuck threshold of one minute.
 */
@TestPropertySource(properties = {
        "billing.payments.reconcile-interval=PT0.2S",
        "billing.payments.stuck-after=PT1M"
})
class ScheduledReconciliationIntegrationTest extends PaymentIntegrationSupport {

    @Test
    @Tag("risk-time")
    @DisplayName("AC-22: фоновая сверка без вызова /reconcile закрывает зависший платёж не позже чем через 5 с")
    void ac22BackgroundReconciliationSettlesStuckPayment() {
        InvoiceRef invoice = openInvoice();
        String payment = pendingPayment(invoice, "pay-1");
        GATEWAY.always(GatewayStub.CHARGE_STATUS,
                GatewayStub.Reply.of(200, "{\"chargeId\":\"ch_7\",\"status\":\"SUCCEEDED\",\"declineCode\":null}"));

        clock.set(T0.plus(Duration.ofMinutes(2)));

        await().atMost(Duration.ofSeconds(5))
                .until(() -> "SUCCEEDED".equals(api.get("/api/payments/" + payment).text("status")));
        assertEquals("PAID", api.get("/api/invoices/" + invoice.id()).text("status"));
    }
}
