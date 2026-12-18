package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.Payment;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class PaymentQueryServiceTest {

    @Test
    @Tag("risk-order")
    @DisplayName("AC-12: платёж по id, платежи счёта в порядке создания, пустой список; неизвестные id — 404, неверные — 400")
    void ac12ReadsPayments() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();
        fx.gateway.charges.then(GatewayReply.rejected(422));
        Payment first = fx.pay(invoice, "pay-1").payment();
        Payment second = fx.pay(invoice, "pay-2").payment();
        Invoice empty = fx.openInvoice();

        assertEquals(first, fx.queries.getById(" " + first.id() + " "));
        assertEquals(List.of(first, second), fx.queries.listByInvoice(invoice.id()));
        assertEquals(List.of(), fx.queries.listByInvoice(empty.id()));
        assertEquals(List.of("NOT_FOUND", "unknown-1"), codeAndDetail(() -> fx.queries.getById("unknown-1")));
        assertEquals(List.of("NOT_FOUND", "unknown-2"), codeAndDetail(() -> fx.queries.listByInvoice("unknown-2")));
        assertEquals(List.of("NOT_FOUND", "unknown-3"), codeAndDetail(() -> fx.queries.listRefunds("unknown-3")));
        assertEquals(List.of("VALIDATION", "paymentId"), codeAndDetail(() -> fx.queries.getById("bad id")));
        assertEquals(List.of("VALIDATION", "invoiceId"), codeAndDetail(() -> fx.queries.listByInvoice("bad id")));
    }

    @Test
    @Tag("risk-order")
    @DisplayName("AC-27: возвраты платежа в порядке создания, без возвратов — пустой список")
    void ac27ReadsRefunds() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment payment = fx.pay(fx.openInvoice(), "pay-1").payment();
        Payment other = fx.pay(fx.openInvoice(), "pay-1").payment();
        RefundResult first = fx.refund(payment, "ref-1", "30.00");
        RefundResult second = fx.refund(payment, "ref-2", "10.00");

        assertEquals(List.of(first.refund(), second.refund()), fx.queries.listRefunds(payment.id()));
        assertEquals(List.of(), fx.queries.listRefunds(other.id()));
    }

    private static List<String> codeAndDetail(Runnable call) {
        BillingException refusal = assertThrows(BillingException.class, call::run);
        return List.of(refusal.code(), refusal.detail());
    }
}
