package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PaymentServiceTest {

    private static final Instant T0 = PaymentTestFixture.T0;

    @Test
    @Tag("risk-atomicity")
    @Tag("risk-money")
    @DisplayName("AC-1: 201 SUCCEEDED — платёж SUCCEEDED, счёт PAID, outbox INVOICE_PAID и аудит одним шагом")
    void ac1SuccessfulChargePaysInvoice() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();

        PaymentResult result = fx.pay(invoice, "pay-1");

        Payment payment = result.payment();
        assertFalse(result.replayed());
        assertEquals(WriteOutcome.COMPLETED, result.outcome());
        assertEquals(new Payment(payment.id(), invoice.id(), invoice.accountId(), "pay-1", Money.parse("120.50"),
                Money.ZERO, PaymentStatus.SUCCEEDED, "ch_1", null, 1, T0, T0), payment);
        assertEquals(payment, fx.payment(payment.id()));
        assertEquals(List.of(new ChargeOrder(payment.id(), invoice.id(), Money.parse("120.50"))),
                fx.gateway.chargeOrders);
        Invoice paid = fx.invoice(invoice.id());
        assertEquals(InvoiceStatus.PAID, paid.status());
        assertEquals(T0, paid.paidAt());
        OutboxEvent event = fx.outbox.events().get(0);
        assertEquals(1, fx.outbox.events().size());
        assertEquals(List.of("INVOICE", invoice.id(), "INVOICE_PAID", T0),
                List.of(event.aggregateType(), event.aggregateId(), event.eventType(), event.createdAt()));
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("invoiceId", invoice.id());
        payload.put("accountId", invoice.accountId());
        payload.put("subscriptionId", invoice.subscriptionId());
        payload.put("paymentId", payment.id());
        payload.put("amount", "120.50");
        payload.put("paidAt", "2027-03-10T12:00:00Z");
        assertEquals(List.copyOf(payload.entrySet()), List.copyOf(event.payload().entrySet()));
        assertEquals("invoiceId=" + invoice.id() + ",amount=120.50,chargeId=ch_1",
                fx.billing.auditService.listByEntity("PAYMENT", payment.id()).get(0).payload());
        assertEquals(1, fx.auditCount("PAYMENT", payment.id(), "PAYMENT_SUCCEEDED"));
        assertEquals("total=120.50",
                fx.billing.auditService.listByEntity("INVOICE", invoice.id()).get(1).payload());
        assertEquals(1, fx.auditCount("INVOICE", invoice.id(), "INVOICE_PAID"));
    }

    @Test
    @DisplayName("AC-3: 201 PENDING — платёж остаётся PENDING с chargeId, счёт OPEN, outbox и аудит пусты")
    void ac3PendingChargeKeepsPaymentPending() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();
        fx.gateway.charges.always(GatewayReply.answered(new ChargeReply("ch_2", GatewayChargeStatus.PENDING, null)));

        PaymentResult result = fx.pay(invoice, "pay-1");

        assertEquals(WriteOutcome.PENDING, result.outcome());
        Payment stored = fx.payment(result.payment().id());
        assertEquals(List.of(PaymentStatus.PENDING, "ch_2", 1), List.of(stored.status(), stored.chargeId(),
                stored.attempts()));
        assertNull(stored.failureReason());
        assertEquals(InvoiceStatus.OPEN, fx.invoice(invoice.id()).status());
        assertTrue(fx.outbox.events().isEmpty());
        assertEquals(0, fx.auditCount("PAYMENT", stored.id(), "PAYMENT_SUCCEEDED"));
    }

    @Test
    @Tag("risk-state")
    @DisplayName("AC-4: 201 DECLINED — платёж FAILED с DECLINED:<код>, счёт OPEN, outbox PAYMENT_FAILED; новая попытка проходит")
    void ac4DeclinedChargeFailsPaymentAndAllowsNewAttempt() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();
        fx.gateway.charges.then(GatewayReply.answered(
                new ChargeReply("ch_3", GatewayChargeStatus.DECLINED, "insufficient_funds")));

        PaymentResult declined = fx.pay(invoice, "pay-1");

        Payment failed = declined.payment();
        assertEquals(WriteOutcome.COMPLETED, declined.outcome());
        assertEquals(List.of(PaymentStatus.FAILED, "ch_3", "DECLINED:insufficient_funds", 1),
                List.of(failed.status(), failed.chargeId(), failed.failureReason(), failed.attempts()));
        assertEquals(failed, fx.payment(failed.id()));
        Invoice open = fx.invoice(invoice.id());
        assertEquals(InvoiceStatus.OPEN, open.status());
        assertNull(open.paidAt());
        OutboxEvent event = fx.outbox.events().get(0);
        assertEquals(List.of("PAYMENT", failed.id(), "PAYMENT_FAILED"),
                List.of(event.aggregateType(), event.aggregateId(), event.eventType()));
        assertEquals(Map.of("paymentId", failed.id(), "invoiceId", invoice.id(), "reason",
                "DECLINED:insufficient_funds"), event.payload());
        assertEquals(0, fx.auditCount("INVOICE", invoice.id(), "INVOICE_PAID"));

        PaymentResult second = fx.pay(invoice, "pay-2");

        assertEquals(PaymentStatus.SUCCEEDED, second.payment().status());
        assertEquals(InvoiceStatus.PAID, fx.invoice(invoice.id()).status());
    }

    @Test
    @DisplayName("AC-4: DECLINED без declineCode — failureReason \"DECLINED:\"")
    void ac4DeclinedWithoutCode() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();
        fx.gateway.charges.then(GatewayReply.answered(new ChargeReply("ch_3", GatewayChargeStatus.DECLINED, null)));

        Payment failed = fx.pay(invoice, "pay-1").payment();

        assertEquals("DECLINED:", failed.failureReason());
        assertEquals("DECLINED:", fx.outbox.events().get(0).payload().get("reason"));
    }

    @ParameterizedTest(name = "AC-5: отказ шлюза {0} — один вызов, FAILED GATEWAY_REJECTED:{0}")
    @ValueSource(ints = {400, 409, 422})
    @Tag("risk-infra-errors")
    void ac5GatewayRejectionFailsWithoutRetry(int httpStatus) {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();
        fx.gateway.charges.always(GatewayReply.rejected(httpStatus));

        PaymentResult result = fx.pay(invoice, "pay-1");

        Payment failed = result.payment();
        assertEquals(WriteOutcome.COMPLETED, result.outcome());
        assertEquals(1, fx.gateway.chargeOrders.size());
        assertTrue(fx.pause.delays.isEmpty());
        assertEquals(List.of(PaymentStatus.FAILED, "GATEWAY_REJECTED:" + httpStatus, 1),
                List.of(failed.status(), failed.failureReason(), failed.attempts()));
        assertNull(failed.chargeId());
        assertEquals("GATEWAY_REJECTED:" + httpStatus, fx.outbox.eventsOfType("PAYMENT_FAILED").get(0)
                .payload().get("reason"));
        assertEquals(InvoiceStatus.OPEN, fx.invoice(invoice.id()).status());
    }

    @Test
    @Tag("risk-infra-errors")
    @DisplayName("AC-7: шлюз всегда недоступен — max-attempts вызовов, 202 PENDING без chargeId, attempts 3")
    void ac7ExhaustedRetriesLeavePaymentPending() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();
        fx.gateway.charges.always(GatewayReply.unavailable());

        PaymentResult result = fx.pay(invoice, "pay-1");

        Payment pending = fx.payment(result.payment().id());
        assertEquals(WriteOutcome.PENDING, result.outcome());
        assertEquals(3, fx.gateway.chargeOrders.size());
        assertEquals(List.of(PaymentStatus.PENDING, 3), List.of(pending.status(), pending.attempts()));
        assertNull(pending.chargeId());
        assertNull(pending.failureReason());
        assertEquals(InvoiceStatus.OPEN, fx.invoice(invoice.id()).status());
        assertTrue(fx.outbox.events().isEmpty());
    }

    @Test
    @DisplayName("AC-7: max-attempts 1 — один вызов, attempts 1, без паузы")
    void ac7SingleAttempt() {
        PaymentTestFixture fx = new PaymentTestFixture(new RetrySettings(1, Duration.ofMillis(200)));
        Invoice invoice = fx.openInvoice();
        fx.gateway.charges.always(GatewayReply.unavailable());

        Payment pending = fx.pay(invoice, "pay-1").payment();

        assertEquals(1, fx.gateway.chargeOrders.size());
        assertEquals(1, pending.attempts());
        assertTrue(fx.pause.delays.isEmpty());
    }

    @Test
    @Tag("risk-replay")
    @DisplayName("AC-10: повтор ключа после SUCCEEDED и FAILED — 200 с текущим состоянием без вызова шлюза")
    void ac10ReplayReturnsCurrentStateWithoutGatewayCall() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice paidInvoice = fx.openInvoice();
        Payment succeeded = fx.pay(paidInvoice, "pay-1").payment();
        Invoice declinedInvoice = fx.openInvoice();
        fx.gateway.charges.then(GatewayReply.answered(new ChargeReply("ch_3", GatewayChargeStatus.DECLINED, "x")));
        Payment failed = fx.pay(declinedInvoice, "pay-1").payment();
        int calls = fx.gateway.chargeOrders.size();
        int events = fx.outbox.events().size();

        PaymentResult replayPaid = fx.pay(paidInvoice, " pay-1 ");
        PaymentResult replayFailed = fx.pay(declinedInvoice, "pay-1");

        assertTrue(replayPaid.replayed());
        assertEquals(WriteOutcome.REPLAYED, replayPaid.outcome());
        assertEquals(succeeded, replayPaid.payment());
        assertEquals(failed, replayFailed.payment());
        assertTrue(replayFailed.replayed());
        assertEquals(calls, fx.gateway.chargeOrders.size());
        assertEquals(events, fx.outbox.events().size());
        assertEquals(1, fx.auditCount("PAYMENT", succeeded.id(), "PAYMENT_SUCCEEDED"));
    }

    @Test
    @Tag("risk-storage")
    @DisplayName("AC-11(а): invoiceId проверяется раньше ключа, ключ — 1–64 символа формата ключа")
    void ac11ValidationOfInvoiceIdAndKey() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();

        assertEquals("invoiceId", rejection(fx, "bad id", null).detail());
        for (String key : new String[] {null, "", "   ", "k".repeat(65), "bad key"}) {
            BillingException invalid = rejection(fx, invoice.id(), key);
            assertEquals(List.of("VALIDATION", "idempotencyKey"), List.of(invalid.code(), invalid.detail()));
        }
        assertEquals(PaymentStatus.SUCCEEDED, fx.pay(invoice, "k".repeat(64)).payment().status());
        assertEquals(1, fx.gateway.chargeOrders.size());
    }

    @Test
    @Tag("risk-state")
    @DisplayName("AC-11(б–д): нет счёта — 404, счёт не OPEN — 422, платёж в обработке — 409; шлюз не вызывается")
    void ac11RefusalsInOrder() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice paid = fx.openInvoice();
        fx.billing.invoiceService.pay(paid.id());
        Invoice voided = fx.openInvoice();
        fx.billing.invoiceService.voidInvoice(voided.id());
        Invoice busy = fx.openInvoice();
        Payment inProgress = fx.storePendingPayment(busy, "pay-1");

        BillingException missing = rejection(fx, "unknown-1", "pay-1");
        assertEquals(List.of("NOT_FOUND", "unknown-1"), List.of(missing.code(), missing.detail()));
        assertEquals("idempotencyKey", rejection(fx, "unknown-1", "bad key").detail());
        assertEquals(List.of("INVOICE_NOT_OPEN", "PAID"), codeAndDetail(rejection(fx, paid.id(), "pay-1")));
        assertEquals(List.of("INVOICE_NOT_OPEN", "VOID"), codeAndDetail(rejection(fx, voided.id(), "pay-1")));
        BillingException conflict = rejection(fx, busy.id(), "pay-2");
        assertEquals(BillingException.Kind.CONFLICT, conflict.kind());
        assertEquals(List.of("PAYMENT_IN_PROGRESS", inProgress.id()), codeAndDetail(conflict));
        assertTrue(fx.gateway.chargeOrders.isEmpty());
        assertEquals(1, fx.payments.all().size());
    }

    @Test
    @Tag("risk-race")
    @Tag("risk-state")
    @DisplayName("AC-37: итог списания при записи, уже закрытой другим путём, — без счёта, outbox и аудита, текущее состояние")
    void ac37ClosedElsewhereWritesNothing() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();
        fx.gateway.charges.onCall(() -> {
            Payment pending = fx.payments.findPendingByInvoice(invoice.id()).orElseThrow();
            fx.payments.closeElsewhereOnNextUpdate(new Payment(pending.id(), pending.invoiceId(),
                    pending.accountId(), pending.idempotencyKey(), pending.amount(), Money.ZERO,
                    PaymentStatus.FAILED, "ch_web", "DECLINED:card_declined", 0, T0, T0));
        });

        PaymentResult result = fx.pay(invoice, "pay-1");

        assertEquals(WriteOutcome.COMPLETED, result.outcome());
        assertEquals(List.of(PaymentStatus.FAILED, "ch_web", 0),
                List.of(result.payment().status(), result.payment().chargeId(), result.payment().attempts()));
        assertEquals(InvoiceStatus.OPEN, fx.invoice(invoice.id()).status());
        assertTrue(fx.outbox.events().isEmpty());
        assertEquals(0, fx.auditCount("PAYMENT", result.payment().id(), "PAYMENT_SUCCEEDED"));
    }

    @Test
    @Tag("risk-time")
    @DisplayName("AC-39: createdAt, updatedAt, paidAt, время outbox и аудита — из Clock")
    void ac39TimestampsComeFromClock() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();
        Instant later = Instant.parse("2027-03-11T08:30:00Z");
        fx.gateway.charges.onCall(() -> fx.setNow(later));

        Payment payment = fx.pay(invoice, "pay-1").payment();

        assertEquals(T0, payment.createdAt());
        assertEquals(later, payment.updatedAt());
        assertEquals(later, fx.invoice(invoice.id()).paidAt());
        assertEquals(later, fx.outbox.events().get(0).createdAt());
        assertEquals("2027-03-11T08:30:00Z", fx.outbox.events().get(0).payload().get("paidAt"));
        assertEquals(later, fx.billing.auditService.listByEntity("PAYMENT", payment.id()).get(0).occurredAt());
    }

    private static BillingException rejection(PaymentTestFixture fx, String invoiceId, String key) {
        return assertThrows(BillingException.class,
                () -> fx.paymentService.pay(new CreatePaymentCommand(invoiceId, key)));
    }

    private static List<String> codeAndDetail(BillingException ex) {
        return List.of(ex.code(), ex.detail());
    }
}
