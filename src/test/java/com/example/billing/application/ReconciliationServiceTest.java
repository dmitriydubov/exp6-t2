package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class ReconciliationServiceTest {

    private static final Instant JUST_BEFORE = Instant.parse("2027-03-10T12:14:59Z");
    private static final Instant THRESHOLD = Instant.parse("2027-03-10T12:15:00Z");

    @Test
    @Tag("risk-time")
    @DisplayName("AC-20: за секунду до порога сверка ничего не проверяет и не вызывает шлюз")
    void ac20NothingBeforeThreshold() {
        PaymentTestFixture fx = new PaymentTestFixture();
        fx.storePendingPayment(fx.openInvoice(), "p1");
        fx.setNow(JUST_BEFORE);

        assertEquals(new ReconcileReport(0, 0, 0, 0), fx.reconciliation.reconcile());
        assertEquals(0, fx.gateway.totalCalls());
    }

    @Test
    @Tag("risk-time")
    @Tag("risk-atomicity")
    @DisplayName("AC-20: на пороге 200 SUCCEEDED — платёж SUCCEEDED с ch_7, счёт PAID с paidAt из часов, outbox и аудит")
    void ac20LookupSucceeded() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();
        Payment pending = fx.storePendingPayment(invoice, "p1");
        fx.setNow(THRESHOLD);
        fx.gateway.chargeLookups.always(GatewayReply.answered(
                new ChargeReply("ch_7", GatewayChargeStatus.SUCCEEDED, null)));

        assertEquals(new ReconcileReport(1, 1, 0, 0), fx.reconciliation.reconcile());

        Payment paid = fx.payment(pending.id());
        assertEquals(List.of(PaymentStatus.SUCCEEDED, "ch_7", THRESHOLD),
                List.of(paid.status(), paid.chargeId(), paid.updatedAt()));
        assertEquals(List.of(InvoiceStatus.PAID, THRESHOLD),
                List.of(fx.invoice(invoice.id()).status(), fx.invoice(invoice.id()).paidAt()));
        assertEquals("2027-03-10T12:15:00Z", fx.outbox.eventsOfType("INVOICE_PAID").get(0).payload().get("paidAt"));
        assertEquals(1, fx.auditCount("INVOICE", invoice.id(), "INVOICE_PAID"));
        assertEquals(List.of(pending.id()), fx.gateway.chargeLookupIds);
    }

    @Test
    @DisplayName("AC-20: 200 DECLINED — failed 1, DECLINED:<код>; 404 — failed 1, NOT_CHARGED; outbox PAYMENT_FAILED")
    void ac20LookupFailures() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment declined = fx.storePendingPayment(fx.openInvoice(), "p1");
        Payment missing = fx.storePendingPayment(fx.openInvoice(), "p2");
        fx.setNow(THRESHOLD);
        fx.gateway.chargeLookups.then(GatewayReply.answered(
                new ChargeReply("ch_7", GatewayChargeStatus.DECLINED, "do_not_honor")), GatewayReply.notFound());

        assertEquals(new ReconcileReport(2, 0, 2, 0), fx.reconciliation.reconcile());

        assertEquals(List.of(PaymentStatus.FAILED, "DECLINED:do_not_honor", "ch_7"), List.of(
                fx.payment(declined.id()).status(), fx.payment(declined.id()).failureReason(),
                fx.payment(declined.id()).chargeId()));
        assertEquals(List.of(PaymentStatus.FAILED, "NOT_CHARGED"),
                List.of(fx.payment(missing.id()).status(), fx.payment(missing.id()).failureReason()));
        assertNull(fx.payment(missing.id()).chargeId());
        assertEquals(List.of("DECLINED:do_not_honor", "NOT_CHARGED"), fx.outbox.eventsOfType("PAYMENT_FAILED")
                .stream().map(event -> event.payload().get("reason")).toList());
    }

    @Test
    @Tag("risk-infra-errors")
    @DisplayName("AC-20: 200 PENDING и временная ошибка — stillPending без изменений, один вызов на запись за прогон")
    void ac20LookupLeavesPending() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment first = fx.storePendingPayment(fx.openInvoice(), "p1");
        Payment second = fx.storePendingPayment(fx.openInvoice(), "p2");
        Payment third = fx.storePendingPayment(fx.openInvoice(), "p3");
        fx.setNow(THRESHOLD);
        fx.gateway.chargeLookups.then(
                GatewayReply.answered(new ChargeReply("ch_7", GatewayChargeStatus.PENDING, null)),
                GatewayReply.unavailable(), GatewayReply.rejected(400));

        assertEquals(new ReconcileReport(3, 0, 0, 3), fx.reconciliation.reconcile());

        assertEquals(List.of(first, second, third), List.of(fx.payment(first.id()), fx.payment(second.id()),
                fx.payment(third.id())));
        assertEquals(3, fx.gateway.chargeLookupIds.size());
        assertTrue(fx.outbox.events().isEmpty());
    }

    @Test
    @Tag("risk-state")
    @DisplayName("AC-20: платежи SUCCEEDED и FAILED не проверяются; закрытая между отбором и итогом запись — только checked")
    void ac20ClosedPaymentsAreSkippedOrCountedAsChecked() {
        PaymentTestFixture fx = new PaymentTestFixture();
        fx.pay(fx.openInvoice(), "paid");
        fx.gateway.charges.then(GatewayReply.rejected(422));
        fx.pay(fx.openInvoice(), "failed");
        Payment raced = fx.storePendingPayment(fx.openInvoice(), "p1");
        Payment closed = new Payment(raced.id(), raced.invoiceId(), raced.accountId(), raced.idempotencyKey(),
                raced.amount(), Money.ZERO, PaymentStatus.FAILED, "ch_w", "DECLINED:", 3, raced.createdAt(), THRESHOLD);
        fx.setNow(THRESHOLD);
        fx.gateway.chargeLookups.onCall(() -> fx.payments.store(closed)).always(GatewayReply.answered(
                new ChargeReply("ch_7", GatewayChargeStatus.SUCCEEDED, null)));

        assertEquals(new ReconcileReport(1, 0, 0, 0), fx.reconciliation.reconcile());

        assertEquals(List.of(raced.id()), fx.gateway.chargeLookupIds);
        assertEquals(closed, fx.payment(raced.id()));
        assertTrue(fx.outbox.eventsOfType("INVOICE_PAID").stream()
                .noneMatch(event -> event.aggregateId().equals(raced.invoiceId())));
    }

    @Test
    @Tag("risk-money")
    @DisplayName("AC-21: возврат PENDING — 200 SUCCEEDED даёт re_7 и кредит платежа, счётчики суммируют платежи и возвраты")
    void ac21RefundLookupSucceeded() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment payment = fx.pay(fx.openInvoice(), "pay-1").payment();
        Refund refund = fx.storePendingRefund(payment, "r1", "30.00");
        fx.storePendingPayment(fx.openInvoice(), "other");
        fx.setNow(THRESHOLD);
        fx.gateway.chargeLookups.always(GatewayReply.unavailable());
        fx.gateway.refundLookups.always(GatewayReply.answered(new RefundReply("re_7", GatewayRefundStatus.SUCCEEDED)));

        assertEquals(new ReconcileReport(2, 1, 0, 1), fx.reconciliation.reconcile());

        Refund settled = fx.refund(refund.id());
        assertEquals(List.of(RefundStatus.SUCCEEDED, "re_7", THRESHOLD),
                List.of(settled.status(), settled.gatewayRefundId(), settled.updatedAt()));
        Payment credited = fx.payment(payment.id());
        assertEquals(List.of(PaymentStatus.PARTIALLY_REFUNDED, Money.parse("30.00")),
                List.of(credited.status(), credited.refundedAmount()));
        assertEquals("30.00", fx.outbox.eventsOfType("PAYMENT_REFUNDED").get(0).payload().get("refundedTotal"));
        assertEquals(List.of(refund.id()), fx.gateway.refundLookupIds);
    }

    @Test
    @DisplayName("AC-21: возврат — 200 FAILED, 404 и 503; закрытый другим путём — только checked")
    void ac21RefundLookupOtherAnswers() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment payment = fx.pay(fx.openInvoice(), "pay-1").payment();
        Refund failed = fx.storePendingRefund(payment, "r1", "10.00");
        Refund missing = fx.storePendingRefund(payment, "r2", "10.00");
        Refund unavailable = fx.storePendingRefund(payment, "r3", "10.00");
        Refund raced = fx.storePendingRefund(payment, "r4", "10.00");
        Refund closed = new Refund(raced.id(), payment.id(), "r4", raced.amount(), RefundStatus.FAILED, null,
                "FAILED", raced.createdAt(), THRESHOLD);
        fx.setNow(THRESHOLD);
        fx.gateway.refundLookups.then(
                GatewayReply.answered(new RefundReply("re_8", GatewayRefundStatus.FAILED)),
                GatewayReply.notFound(), GatewayReply.unavailable());
        fx.gateway.refundLookups.always(GatewayReply.answered(new RefundReply("re_9", GatewayRefundStatus.SUCCEEDED)));
        fx.gateway.refundLookups.onCall(() -> {
            if (fx.gateway.refundLookupIds.size() == 4) {
                fx.refunds.store(closed);
            }
        });

        assertEquals(new ReconcileReport(4, 0, 2, 1), fx.reconciliation.reconcile());

        assertEquals(List.of(RefundStatus.FAILED, "FAILED", "re_8"), List.of(fx.refund(failed.id()).status(),
                fx.refund(failed.id()).failureReason(), fx.refund(failed.id()).gatewayRefundId()));
        assertEquals(List.of(RefundStatus.FAILED, "NOT_REFUNDED"),
                List.of(fx.refund(missing.id()).status(), fx.refund(missing.id()).failureReason()));
        assertEquals(unavailable, fx.refund(unavailable.id()));
        assertEquals(closed, fx.refund(raced.id()));
        assertEquals(Money.ZERO, fx.payment(payment.id()).refundedAmount());
        assertEquals(PaymentStatus.SUCCEEDED, fx.payment(payment.id()).status());
    }
}
