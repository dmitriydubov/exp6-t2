package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RefundServiceTest {

    private static final Instant T0 = PaymentTestFixture.T0;

    @Test
    @Tag("risk-money")
    @Tag("risk-atomicity")
    @DisplayName("AC-23: возвраты 30.00 и 90.50 — PARTIALLY_REFUNDED, затем REFUNDED; outbox и аудит; 0.01 сверх — 422")
    void ac23PartialThenFullRefund() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();
        Payment payment = fx.pay(invoice, "pay-1").payment();

        RefundResult first = fx.refund(payment, "ref-1", "30.00");

        Refund refund = first.refund();
        assertFalse(first.replayed());
        assertEquals(WriteOutcome.COMPLETED, first.outcome());
        assertEquals(new Refund(refund.id(), payment.id(), "ref-1", Money.parse("30.00"), RefundStatus.SUCCEEDED,
                "re_1", null, T0, T0), refund);
        assertEquals(refund, fx.refund(refund.id()));
        assertEquals(List.of(new RefundOrder(refund.id(), "ch_1", Money.parse("30.00"))), fx.gateway.refundOrders);
        Payment partially = fx.payment(payment.id());
        assertEquals(List.of(PaymentStatus.PARTIALLY_REFUNDED, Money.parse("30.00")),
                List.of(partially.status(), partially.refundedAmount()));
        OutboxEvent refunded = fx.outbox.eventsOfType("PAYMENT_REFUNDED").get(0);
        assertEquals(List.of("PAYMENT", payment.id()), List.of(refunded.aggregateType(), refunded.aggregateId()));
        assertEquals(List.of("paymentId", "refundId", "amount", "refundedTotal"),
                List.copyOf(refunded.payload().keySet()));
        assertEquals(Map.of("paymentId", payment.id(), "refundId", refund.id(), "amount", "30.00",
                "refundedTotal", "30.00"), refunded.payload());
        assertEquals("refundId=" + refund.id() + ",amount=30.00,refundedTotal=30.00",
                fx.billing.auditService.listByEntity("PAYMENT", payment.id()).get(1).payload());

        RefundResult second = fx.refund(payment, "ref-2", "90.50");

        assertEquals(RefundStatus.SUCCEEDED, second.refund().status());
        Payment full = fx.payment(payment.id());
        assertEquals(List.of(PaymentStatus.REFUNDED, Money.parse("120.50")),
                List.of(full.status(), full.refundedAmount()));
        assertEquals("120.50", fx.outbox.eventsOfType("PAYMENT_REFUNDED").get(1).payload().get("refundedTotal"));
        assertEquals(2, fx.auditCount("PAYMENT", payment.id(), "PAYMENT_REFUNDED"));
        assertEquals(InvoiceStatus.PAID, fx.invoice(invoice.id()).status());

        BillingException third = assertThrows(BillingException.class, () -> fx.refund(payment, "ref-3", "0.01"));
        assertEquals(List.of("PAYMENT_NOT_REFUNDABLE", "REFUNDED"), List.of(third.code(), third.detail()));
    }

    @Test
    @DisplayName("AC-24: шлюз отвечает FAILED — возврат FAILED с причиной FAILED, платёж не меняется, outbox пуст")
    void ac24GatewayFailedRefund() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment payment = fx.pay(fx.openInvoice(), "pay-1").payment();
        fx.gateway.refunds.then(GatewayReply.answered(new RefundReply("re_2", GatewayRefundStatus.FAILED)));
        int events = fx.outbox.events().size();

        RefundResult result = fx.refund(payment, "ref-1", "30.00");

        assertEquals(WriteOutcome.COMPLETED, result.outcome());
        assertEquals(List.of(RefundStatus.FAILED, "re_2", "FAILED"), List.of(result.refund().status(),
                result.refund().gatewayRefundId(), result.refund().failureReason()));
        assertEquals(payment, fx.payment(payment.id()));
        assertEquals(events, fx.outbox.events().size());
    }

    @ParameterizedTest(name = "AC-24: отказ шлюза {0} — один вызов, возврат FAILED GATEWAY_REJECTED:{0}")
    @ValueSource(ints = {400, 409, 422})
    void ac24GatewayRejectedRefund(int httpStatus) {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment payment = fx.pay(fx.openInvoice(), "pay-1").payment();
        fx.gateway.refunds.always(GatewayReply.rejected(httpStatus));

        Refund refund = fx.refund(payment, "ref-1", "30.00").refund();

        assertEquals(1, fx.gateway.refundOrders.size());
        assertEquals(List.of(RefundStatus.FAILED, "GATEWAY_REJECTED:" + httpStatus),
                List.of(refund.status(), refund.failureReason()));
        assertNull(refund.gatewayRefundId());
        assertEquals(payment, fx.payment(payment.id()));
    }

    @Test
    @Tag("risk-infra-errors")
    @DisplayName("AC-24: 503, затем успех — 2 вызова с одним ключом; всегда 503 — 3 вызова и 202 PENDING")
    void ac24RetriesOfRefund() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment payment = fx.pay(fx.openInvoice(), "pay-1").payment();
        fx.gateway.refunds.then(GatewayReply.unavailable());

        RefundResult retried = fx.refund(payment, "ref-1", "30.00");

        assertEquals(RefundStatus.SUCCEEDED, retried.refund().status());
        assertEquals(2, fx.gateway.refundOrders.size());
        assertEquals(fx.gateway.refundOrders.get(0), fx.gateway.refundOrders.get(1));

        fx.gateway.refunds.always(GatewayReply.unavailable());
        RefundResult pending = fx.refund(payment, "ref-2", "30.00");

        assertEquals(WriteOutcome.PENDING, pending.outcome());
        assertEquals(RefundStatus.PENDING, fx.refund(pending.refund().id()).status());
        assertEquals(5, fx.gateway.refundOrders.size());
        assertEquals(Money.parse("30.00"), fx.payment(payment.id()).refundedAmount());
    }

    @Test
    @Tag("risk-replay")
    @DisplayName("AC-25: повтор ref-1 с 30.00 и 30 — 200 без вызова шлюза; 31.00 — 409; повтор после REFUNDED — 200")
    void ac25RefundReplay() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment payment = fx.pay(fx.openInvoice(), "pay-1").payment();
        Refund refund = fx.refund(payment, "ref-1", "30.00").refund();

        RefundResult replay = fx.refund(payment, "ref-1", "30.00");
        RefundResult replayShort = fx.refund(payment, " ref-1 ", "30");

        assertTrue(replay.replayed());
        assertEquals(WriteOutcome.REPLAYED, replay.outcome());
        assertEquals(refund, replay.refund());
        assertEquals(refund, replayShort.refund());
        assertEquals(1, fx.gateway.refundOrders.size());
        BillingException conflict = assertThrows(BillingException.class, () -> fx.refund(payment, "ref-1", "31.00"));
        assertEquals(BillingException.Kind.CONFLICT, conflict.kind());
        assertEquals(List.of("IDEMPOTENCY_CONFLICT", "ref-1"), List.of(conflict.code(), conflict.detail()));

        fx.refund(payment, "ref-2", "90.50");
        RefundResult afterFull = fx.refund(payment, "ref-1", "30.00");

        assertTrue(afterFull.replayed());
        assertEquals(PaymentStatus.REFUNDED, fx.payment(payment.id()).status());
    }

    @Test
    @Tag("risk-input-cost")
    @Tag("risk-money")
    @Tag("risk-storage")
    @DisplayName("AC-26(а): paymentId, ключ и amount проверяются по порядку; 1E+20000000 отвергается быстро")
    void ac26Validation() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment payment = fx.pay(fx.openInvoice(), "pay-1").payment();

        assertEquals("paymentId", rejection(fx, "bad id", "bad key", null).detail());
        for (String key : new String[] {null, "", "   ", "k".repeat(65), "bad key"}) {
            assertEquals("idempotencyKey", rejection(fx, payment.id(), key, "abc").detail());
        }
        for (String amount : new String[] {null, "", "0.00", "-1.00", "-0.00", "30.001", "abc", "1000000000000.00",
                "1E-20000000", " ".repeat(10) + "1".repeat(65)}) {
            BillingException invalid = rejection(fx, payment.id(), "ref-1", amount);
            assertEquals(List.of("VALIDATION", "amount"), List.of(invalid.code(), invalid.detail()));
        }
        assertTimeoutPreemptively(Duration.ofSeconds(1),
                () -> assertEquals("amount", rejection(fx, payment.id(), "ref-1", "1E+20000000").detail()));
        assertEquals(Money.parse("999999999999.99"), AmountValidator.requirePositiveAmount("999999999999.99", "a"));
        assertEquals(Money.parse("100000000000.00"), AmountValidator.requirePositiveAmount("1E+11", "a"));
        assertEquals(Money.parse("30.00"), AmountValidator.requirePositiveAmount(" 30.0000 ", "a"));
        assertTrue(fx.gateway.refundOrders.isEmpty());
        assertEquals(RefundStatus.SUCCEEDED, fx.refund(payment, "ref-1", "0.01").refund().status());
    }

    @Test
    @Tag("risk-state")
    @DisplayName("AC-26(б–г): нет платежа — 404; платёж PENDING, FAILED, REFUNDED — 422 PAYMENT_NOT_REFUNDABLE")
    void ac26PaymentStateRefusals() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment pending = fx.storePendingPayment(fx.openInvoice(), "pay-p");
        fx.gateway.charges.then(GatewayReply.rejected(422));
        Payment failed = fx.pay(fx.openInvoice(), "pay-f").payment();
        Payment refunded = fx.pay(fx.openInvoice(), "pay-r").payment();
        fx.refund(refunded, "ref-all", "120.50");
        int calls = fx.gateway.refundOrders.size();

        BillingException missing = rejection(fx, "unknown-1", "ref-1", "1.00");
        assertEquals(List.of("NOT_FOUND", "unknown-1"), List.of(missing.code(), missing.detail()));
        assertEquals(List.of("PAYMENT_NOT_REFUNDABLE", "PENDING"), codeAndDetail(rejection(fx, pending.id(), "r", "1")));
        assertEquals(List.of("PAYMENT_NOT_REFUNDABLE", "FAILED"), codeAndDetail(rejection(fx, failed.id(), "r", "1")));
        BillingException full = rejection(fx, refunded.id(), "r", "1");
        assertEquals(BillingException.Kind.UNPROCESSABLE, full.kind());
        assertEquals(List.of("PAYMENT_NOT_REFUNDABLE", "REFUNDED"), codeAndDetail(full));
        assertEquals(calls, fx.gateway.refundOrders.size());
        assertEquals(1, fx.refunds.all().size());
    }

    @Test
    @Tag("risk-money")
    @Tag("risk-race")
    @DisplayName("AC-26(д): остаток 40.50 после 30.00 SUCCEEDED и 50.00 PENDING — 40.51 отвергнут, 40.50 проходит")
    void ac26BalanceCountsSucceededAndPendingRefunds() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment payment = fx.pay(fx.openInvoice(), "pay-1").payment();
        fx.refund(payment, "ref-1", "30.00");
        fx.gateway.refunds.then(GatewayReply.unavailable(), GatewayReply.unavailable(), GatewayReply.unavailable());
        assertEquals(RefundStatus.PENDING, fx.refund(payment, "ref-2", "50.00").refund().status());
        int calls = fx.gateway.refundOrders.size();

        BillingException exceeds = rejection(fx, payment.id(), "ref-3", "40.51");

        assertEquals(List.of("REFUND_EXCEEDS_PAYMENT", "40.50"), codeAndDetail(exceeds));
        assertEquals(calls, fx.gateway.refundOrders.size());
        assertEquals(RefundStatus.SUCCEEDED, fx.refund(payment, "ref-3", "40.50").refund().status());
        assertEquals(Money.parse("70.50"), fx.payment(payment.id()).refundedAmount());
    }

    @Test
    @Tag("risk-race")
    @DisplayName("AC-37: итог возврата при записи, закрытой другим путём, — платёж, outbox и аудит не меняются")
    void ac37RefundClosedElsewhereWritesNothing() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment payment = fx.pay(fx.openInvoice(), "pay-1").payment();
        int events = fx.outbox.events().size();
        fx.gateway.refunds.onCall(() -> {
            Refund pending = fx.refunds.all().get(0);
            fx.refunds.closeElsewhereOnNextUpdate(new Refund(pending.id(), pending.paymentId(),
                    pending.idempotencyKey(), pending.amount(), RefundStatus.FAILED, null, "NOT_REFUNDED", T0, T0));
        });

        RefundResult result = fx.refund(payment, "ref-1", "30.00");

        assertEquals(WriteOutcome.COMPLETED, result.outcome());
        assertEquals(List.of(RefundStatus.FAILED, "NOT_REFUNDED"),
                List.of(result.refund().status(), result.refund().failureReason()));
        assertEquals(payment, fx.payment(payment.id()));
        assertEquals(events, fx.outbox.events().size());
        assertEquals(0, fx.auditCount("PAYMENT", payment.id(), "PAYMENT_REFUNDED"));
    }

    private static BillingException rejection(PaymentTestFixture fx, String paymentId, String key, String amount) {
        return assertThrows(BillingException.class,
                () -> fx.refundService.refund(new CreateRefundCommand(paymentId, key, amount)));
    }

    private static List<String> codeAndDetail(BillingException ex) {
        return List.of(ex.code(), ex.detail());
    }
}
