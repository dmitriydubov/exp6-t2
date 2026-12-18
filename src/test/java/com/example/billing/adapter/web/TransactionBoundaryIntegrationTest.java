package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.example.billing.application.AuditEventRepository;
import com.example.billing.application.ChargeOrder;
import com.example.billing.application.ChargeReply;
import com.example.billing.application.GatewayReply;
import com.example.billing.application.PaymentGateway;
import com.example.billing.application.RefundOrder;
import com.example.billing.application.RefundReply;
import com.example.billing.application.WebhookSigner;
import com.example.billing.domain.AuditEvent;
import com.example.billing.support.ApiClient.Reply;
import com.example.billing.support.GatewayStub;
import com.example.billing.support.PaymentScenario.InvoiceRef;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Transaction boundaries of the write steps: no gateway call inside a database transaction, and a failure on the
 * last write of a step rolls the whole step back.
 */
@Import(TransactionBoundaryIntegrationTest.GatewayCallProbe.class)
class TransactionBoundaryIntegrationTest extends PaymentIntegrationSupport {

    static final List<Boolean> CALLS_IN_TRANSACTION = new CopyOnWriteArrayList<>();

    @MockitoSpyBean
    AuditEventRepository auditEvents;

    @Test
    @DisplayName("AC-35: списание, возврат и запросы статуса сверки идут вне транзакции БД")
    void ac35GatewayIsCalledOutsideTransactions() {
        CALLS_IN_TRANSACTION.clear();
        String payment = pay(openInvoice(), "pay-1").text("id");
        refund(payment, "ref-1", "30.00");
        pendingPayment(openInvoice(), "pay-2");
        GATEWAY.always(GatewayStub.REFUND, GatewayStub.Reply.of(503, ""));
        refund(payment, "ref-2", "10.00");
        clock.set(T0.plus(Duration.ofMinutes(15)));

        assertEquals(200, api.post("/api/payments/reconcile", "").status());

        assertEquals(1 + 1 + 3 + 3 + 2, CALLS_IN_TRANSACTION.size());
        assertTrue(CALLS_IN_TRANSACTION.stream().noneMatch(Boolean::booleanValue), CALLS_IN_TRANSACTION::toString);
    }

    @Test
    @Tag("risk-atomicity")
    @DisplayName("AC-36: сбой аудита INVOICE_PAID при итоге списания — 500, платёж PENDING, счёт OPEN, outbox пуст; сверка закрывает")
    void ac36ChargeOutcomeRollsBack() {
        InvoiceRef invoice = openInvoice();
        failOn("INVOICE_PAID");

        Reply failed = pay(invoice, "pay-1");

        assertEquals(500, failed.status());
        String payment = api.get(invoice.paymentsPath()).json().get(0).get("id").asString();
        assertRolledBack(invoice, payment);
        assertEquals("0", api.get("/api/payments/" + payment).text("attempts"));

        reset(auditEvents);
        settleByReconciliation(payment, invoice);
    }

    @Test
    @Tag("risk-atomicity")
    @DisplayName("AC-36: сбой аудита INVOICE_PAID при вебхуке — 500, событие не сохранено, та же доставка затем APPLIED")
    void ac36WebhookRollsBack() {
        InvoiceRef invoice = openInvoice();
        String payment = pendingPayment(invoice, "pay-1");
        String body = WebhookSigner.event("evt_1", "charge.succeeded", "ch_9", payment);
        failOn("INVOICE_PAID");

        assertEquals(500, deliver(body, T0_SECONDS).status());

        assertRolledBack(invoice, payment);
        assertEquals(0, count("payment_gateway_events"));
        reset(auditEvents);
        assertEquals("APPLIED", deliver(body, T0_SECONDS).text("outcome"));
        assertEquals("PAID", api.get("/api/invoices/" + invoice.id()).text("status"));
    }

    @Test
    @Tag("risk-atomicity")
    @DisplayName("AC-36: сбой аудита INVOICE_PAID при сверке — 500 и откат; следующая сверка закрывает платёж")
    void ac36ReconciliationRollsBack() {
        InvoiceRef invoice = openInvoice();
        String payment = pendingPayment(invoice, "pay-1");
        clock.set(T0.plus(Duration.ofMinutes(15)));
        GATEWAY.always(GatewayStub.CHARGE_STATUS,
                GatewayStub.Reply.of(200, "{\"chargeId\":\"ch_7\",\"status\":\"SUCCEEDED\",\"declineCode\":null}"));
        failOn("INVOICE_PAID");

        assertEquals(500, api.post("/api/payments/reconcile", "").status());

        assertRolledBack(invoice, payment);
        reset(auditEvents);
        settleByReconciliation(payment, invoice);
    }

    @Test
    @Tag("risk-atomicity")
    @DisplayName("AC-36: сбой аудита PAYMENT_REFUNDED — 500, возврат PENDING, refundedAmount прежний; сверка закрывает возврат")
    void ac36RefundOutcomeRollsBack() {
        String payment = pay(openInvoice(), "pay-1").text("id");
        failOn("PAYMENT_REFUNDED");

        assertEquals(500, refund(payment, "ref-1", "30.00").status());

        Reply refunds = api.get("/api/payments/" + payment + "/refunds");
        assertEquals("PENDING", refunds.json().get(0).get("status").asString());
        assertEquals(List.of("0.00", "SUCCEEDED"), List.of(api.get("/api/payments/" + payment).text("refundedAmount"),
                api.get("/api/payments/" + payment).text("status")));
        assertEquals(0, outbox("PAYMENT_REFUNDED").size());
        assertEquals(List.of("PAYMENT_SUCCEEDED"), auditTypes("PAYMENT", payment));

        reset(auditEvents);
        clock.set(T0.plus(Duration.ofMinutes(15)));
        GATEWAY.always(GatewayStub.REFUND_STATUS,
                GatewayStub.Reply.of(200, "{\"refundId\":\"re_1\",\"status\":\"SUCCEEDED\"}"));
        assertEquals(1, api.post("/api/payments/reconcile", "").json().get("succeeded").asInt());
        assertEquals("30.00", api.get("/api/payments/" + payment).text("refundedAmount"));
    }

    private void failOn(String eventType) {
        doThrow(new IllegalStateException("audit store is unavailable"))
                .when(auditEvents).append(argThat((AuditEvent event) -> event != null
                        && eventType.equals(event.eventType())));
    }

    private void assertRolledBack(InvoiceRef invoice, String payment) {
        Reply current = api.get("/api/payments/" + payment);
        assertEquals("PENDING", current.text("status"));
        assertEquals("OPEN", api.get("/api/invoices/" + invoice.id()).text("status"));
        assertEquals(0, count("outbox_events"));
        assertEquals(List.of(), auditTypes("PAYMENT", payment));
        assertEquals(List.of("INVOICE_ISSUED"), auditTypes("INVOICE", invoice.id()));
    }

    private void settleByReconciliation(String payment, InvoiceRef invoice) {
        clock.set(T0.plus(Duration.ofMinutes(15)));
        GATEWAY.always(GatewayStub.CHARGE_STATUS,
                GatewayStub.Reply.of(200, "{\"chargeId\":\"ch_7\",\"status\":\"SUCCEEDED\",\"declineCode\":null}"));
        assertEquals(1, api.post("/api/payments/reconcile", "").json().get("succeeded").asInt());
        assertEquals("SUCCEEDED", api.get("/api/payments/" + payment).text("status"));
        assertEquals("PAID", api.get("/api/invoices/" + invoice.id()).text("status"));
        assertEquals(1, outbox("INVOICE_PAID").size());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class GatewayCallProbe {

        @Bean
        static BeanPostProcessor gatewayTransactionProbe() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    return bean instanceof PaymentGateway gateway ? new TransactionRecordingGateway(gateway) : bean;
                }
            };
        }
    }

    private record TransactionRecordingGateway(PaymentGateway delegate) implements PaymentGateway {

        @Override
        public GatewayReply<ChargeReply> charge(ChargeOrder order) {
            return recorded(() -> delegate.charge(order));
        }

        @Override
        public GatewayReply<ChargeReply> findCharge(String paymentId) {
            return recorded(() -> delegate.findCharge(paymentId));
        }

        @Override
        public GatewayReply<RefundReply> refund(RefundOrder order) {
            return recorded(() -> delegate.refund(order));
        }

        @Override
        public GatewayReply<RefundReply> findRefund(String refundId) {
            return recorded(() -> delegate.findRefund(refundId));
        }

        private static <T> T recorded(Supplier<T> call) {
            CALLS_IN_TRANSACTION.add(TransactionSynchronizationManager.isActualTransactionActive());
            return call.get();
        }
    }
}
