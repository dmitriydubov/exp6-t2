package com.example.billing.adapter.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.billing.application.GatewayChargeStatus;
import com.example.billing.application.ChargeReply;
import com.example.billing.application.GatewayReply;
import com.example.billing.application.PaymentTestFixture;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BackgroundJobsTest {

    @Test
    @DisplayName("AC-22: задача сверки только вызывает сервис сверки")
    void ac22ReconciliationJobRunsReconciliation() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment pending = fx.storePendingPayment(fx.openInvoice(), "p1");
        fx.setNow(Instant.parse("2027-03-10T12:15:00Z"));
        fx.gateway.chargeLookups.always(GatewayReply.answered(
                new ChargeReply("ch_7", GatewayChargeStatus.SUCCEEDED, null)));

        new ReconciliationJob(fx.reconciliation).reconcile();

        assertEquals(PaymentStatus.SUCCEEDED, fx.payment(pending.id()).status());
    }

    @Test
    @DisplayName("AC-30: задача публикации только вызывает сервис публикации outbox")
    void ac30PublicationJobPublishesOutbox() {
        PaymentTestFixture fx = new PaymentTestFixture();
        fx.outbox.append(new OutboxEvent("e1", "PAYMENT", "p1", "PAYMENT_FAILED", Map.of("paymentId", "p1"),
                PaymentTestFixture.T0));

        new OutboxPublicationJob(fx.outboxPublishing).publish();

        assertEquals(1, fx.publisher.published.size());
        assertEquals(PaymentTestFixture.T0, fx.outbox.publishedAt("e1"));
    }
}
