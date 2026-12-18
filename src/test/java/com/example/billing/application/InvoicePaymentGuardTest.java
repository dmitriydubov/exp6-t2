package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Payment;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class InvoicePaymentGuardTest {

    @Test
    @Tag("risk-contract")
    @Tag("risk-state")
    @Tag("risk-atomicity")
    @DisplayName("AC-13: ручные pay и void при платеже PENDING — 409 PAYMENT_IN_PROGRESS, счёт не меняется")
    void ac13ManualPayAndVoidRejectedWhilePaymentPending() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();
        Payment pending = fx.storePendingPayment(invoice, "pay-1");

        BillingException pay = assertThrows(BillingException.class, () -> fx.billing.invoiceService.pay(invoice.id()));
        BillingException voided = assertThrows(BillingException.class,
                () -> fx.billing.invoiceService.voidInvoice(invoice.id()));

        for (BillingException refusal : List.of(pay, voided)) {
            assertEquals(BillingException.Kind.CONFLICT, refusal.kind());
            assertEquals(List.of("PAYMENT_IN_PROGRESS", pending.id()), List.of(refusal.code(), refusal.detail()));
        }
        assertEquals(invoice, fx.invoice(invoice.id()));
        assertEquals(1, fx.billing.auditService.listByEntity("INVOICE", invoice.id()).size());
    }

    @Test
    @Tag("risk-contract")
    @Tag("risk-state")
    @DisplayName("AC-13: без платежа PENDING — pay даёт PAID с paidAt из часов, void — VOID, повторный pay — 422; outbox пуст")
    void ac13ManualOperationsWithoutPendingPaymentKeepContract() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice clean = fx.openInvoice();
        Invoice afterFailure = fx.openInvoice();
        fx.gateway.charges.then(GatewayReply.rejected(422));
        fx.pay(afterFailure, "pay-1");
        Instant now = Instant.parse("2027-03-12T09:00:00Z");
        fx.setNow(now);
        int outboxRows = fx.outbox.events().size();

        Invoice paid = fx.billing.invoiceService.pay(clean.id());
        Invoice voided = fx.billing.invoiceService.voidInvoice(afterFailure.id());

        assertEquals(List.of(InvoiceStatus.PAID, now), List.of(paid.status(), paid.paidAt()));
        assertEquals(InvoiceStatus.VOID, voided.status());
        BillingException again = assertThrows(BillingException.class, () -> fx.billing.invoiceService.pay(clean.id()));
        assertEquals(List.of("INVOICE_NOT_OPEN", "PAID"), List.of(again.code(), again.detail()));
        assertEquals(outboxRows, fx.outbox.events().size());
        assertTrue(fx.outbox.eventsOfType("INVOICE_PAID").isEmpty());
    }
}
