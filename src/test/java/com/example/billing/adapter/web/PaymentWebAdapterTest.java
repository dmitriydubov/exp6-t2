package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.billing.adapter.gateway.JacksonWebhookPayloadReader;
import com.example.billing.adapter.web.ApiViews.ErrorView;
import com.example.billing.adapter.web.PaymentApiViews.PaymentRequest;
import com.example.billing.adapter.web.PaymentApiViews.PaymentView;
import com.example.billing.adapter.web.PaymentApiViews.ReconcileView;
import com.example.billing.adapter.web.PaymentApiViews.RefundRequest;
import com.example.billing.adapter.web.PaymentApiViews.RefundView;
import com.example.billing.adapter.web.PaymentApiViews.WebhookAckView;
import com.example.billing.application.BillingException;
import com.example.billing.application.GatewayReply;
import com.example.billing.application.PaymentTestFixture;
import com.example.billing.application.WebhookService;
import com.example.billing.application.WebhookSigner;
import com.example.billing.application.WriteOutcome;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.Payment;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

class PaymentWebAdapterTest {

    private static final String T0 = "2027-03-10T12:00:00Z";

    @Test
    @DisplayName("AC-1: контроллер платежа отвечает 201 с представлением PaymentView, повтор — 200 replayed")
    void ac1PaymentControllerTranslatesResult() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.openInvoice();
        PaymentController controller = new PaymentController(fx.paymentService, fx.queries);

        ResponseEntity<PaymentView> created = controller.pay(invoice.id(), new PaymentRequest("pay-1"));
        ResponseEntity<PaymentView> replay = controller.pay(invoice.id(), new PaymentRequest("pay-1"));

        PaymentView view = created.getBody();
        assertEquals(HttpStatus.CREATED, created.getStatusCode());
        assertEquals(new PaymentView(view.id(), invoice.id(), invoice.accountId(), "120.50", "0.00", "SUCCEEDED",
                "ch_1", null, 1, T0, T0, false), view);
        assertEquals(HttpStatus.OK, replay.getStatusCode());
        assertEquals(new PaymentView(view.id(), invoice.id(), invoice.accountId(), "120.50", "0.00", "SUCCEEDED",
                "ch_1", null, 1, T0, T0, true), replay.getBody());
        assertEquals(List.of(view), controller.listByInvoice(invoice.id()));
        assertEquals(view, controller.get(view.id()));
    }

    @Test
    @DisplayName("AC-3: платёж, оставшийся PENDING, — 202")
    void ac3PendingPaymentIsAccepted() {
        PaymentTestFixture fx = new PaymentTestFixture();
        fx.gateway.charges.always(GatewayReply.unavailable());
        PaymentController controller = new PaymentController(fx.paymentService, fx.queries);

        ResponseEntity<PaymentView> accepted = controller.pay(fx.openInvoice().id(), new PaymentRequest("pay-1"));

        assertEquals(HttpStatus.ACCEPTED, accepted.getStatusCode());
        assertEquals("PENDING", accepted.getBody().status());
        assertEquals(List.of(HttpStatus.OK, HttpStatus.ACCEPTED, HttpStatus.CREATED), List.of(
                PaymentViewMapper.statusOf(WriteOutcome.REPLAYED), PaymentViewMapper.statusOf(WriteOutcome.PENDING),
                PaymentViewMapper.statusOf(WriteOutcome.COMPLETED)));
    }

    @Test
    @DisplayName("AC-23: контроллер возврата — 201 RefundView, повтор 200, список возвратов, 202 при PENDING")
    void ac23RefundControllerTranslatesResult() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment payment = fx.pay(fx.openInvoice(), "pay-1").payment();
        RefundController controller = new RefundController(fx.refundService, fx.queries);

        ResponseEntity<RefundView> created = controller.refund(payment.id(), new RefundRequest("ref-1", "30.00"));
        ResponseEntity<RefundView> replay = controller.refund(payment.id(), new RefundRequest("ref-1", "30"));
        fx.gateway.refunds.always(GatewayReply.unavailable());
        ResponseEntity<RefundView> pending = controller.refund(payment.id(), new RefundRequest("ref-2", "1.00"));

        RefundView view = created.getBody();
        assertEquals(HttpStatus.CREATED, created.getStatusCode());
        assertEquals(new RefundView(view.id(), payment.id(), "30.00", "SUCCEEDED", "re_1", null, T0, T0, false), view);
        assertEquals(HttpStatus.OK, replay.getStatusCode());
        assertEquals(true, replay.getBody().replayed());
        assertEquals(HttpStatus.ACCEPTED, pending.getStatusCode());
        assertEquals(List.of(view, new RefundView(pending.getBody().id(), payment.id(), "1.00", "PENDING", null, null,
                T0, T0, false)), controller.list(payment.id()));
    }

    @Test
    @DisplayName("AC-20: контроллер сверки возвращает счётчики прогона")
    void ac20ReconciliationControllerReturnsCounters() {
        PaymentTestFixture fx = new PaymentTestFixture();

        assertEquals(new ReconcileView(0, 0, 0, 0), new ReconciliationController(fx.reconciliation).reconcile());
    }

    @Test
    @DisplayName("AC-17: контроллер вебхука передаёт заголовок и сырое тело и отвечает {eventId, outcome}")
    void ac17WebhookControllerPassesRawBody() {
        PaymentTestFixture fx = new PaymentTestFixture();
        WebhookService service = new WebhookService(fx.verifier,
                new JacksonWebhookPayloadReader(JsonMapper.builder().build()), fx.paymentLedger);
        GatewayWebhookController controller = new GatewayWebhookController(service);
        String body = WebhookSigner.event("evt_1", "charge.succeeded", "ch_9", "unknown-1");

        WebhookAckView ack = controller.receive(WebhookSigner.header(WebhookSigner.T0_SECONDS, body),
                body.getBytes(StandardCharsets.UTF_8));

        assertEquals(new WebhookAckView("evt_1", "UNKNOWN_PAYMENT"), ack);
        BillingException unsigned = assertThrows(BillingException.class, () -> controller.receive(null, null));
        assertEquals("Gateway-Signature", unsigned.detail());
    }

    @Test
    @Tag("risk-infra-errors")
    @Tag("risk-contract")
    @DisplayName("AC-42: CannotAcquireLockException и QueryTimeoutException — 409 CONCURRENT_MODIFICATION transaction; 401 подписи")
    void ac42TransientDatabaseFailuresAreConflicts() {
        ApiExceptionHandler handler = new ApiExceptionHandler();

        ResponseEntity<ErrorView> lock = handler.handleTransientDatabaseFailure(new CannotAcquireLockException("lock"));
        ResponseEntity<ErrorView> timeout = handler.handleTransientDatabaseFailure(new QueryTimeoutException("wait"));
        ResponseEntity<ErrorView> unauthorized = handler.handleBilling(
                BillingException.unauthorized("STALE_SIGNATURE", "t"));

        for (ResponseEntity<ErrorView> response : List.of(lock, timeout)) {
            assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
            assertEquals(new ErrorView("CONCURRENT_MODIFICATION", "transaction"), response.getBody());
        }
        assertEquals(HttpStatus.UNAUTHORIZED, unauthorized.getStatusCode());
        assertEquals(new ErrorView("STALE_SIGNATURE", "t"), unauthorized.getBody());
    }
}
