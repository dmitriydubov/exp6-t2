package com.example.billing.adapter.web;

import com.example.billing.adapter.web.PaymentApiViews.PaymentView;
import com.example.billing.adapter.web.PaymentApiViews.ReconcileView;
import com.example.billing.adapter.web.PaymentApiViews.RefundView;
import com.example.billing.adapter.web.PaymentApiViews.WebhookAckView;
import com.example.billing.application.PaymentResult;
import com.example.billing.application.ReconcileReport;
import com.example.billing.application.RefundResult;
import com.example.billing.application.WebhookResult;
import com.example.billing.application.WriteOutcome;
import com.example.billing.domain.Money;
import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Maps payments, refunds, reconciliation reports and webhook outcomes to HTTP views and status codes.
 */
public final class PaymentViewMapper {

    private PaymentViewMapper() {
    }

    public static HttpStatus statusOf(WriteOutcome outcome) {
        return switch (outcome) {
            case REPLAYED -> HttpStatus.OK;
            case PENDING -> HttpStatus.ACCEPTED;
            case COMPLETED -> HttpStatus.CREATED;
        };
    }

    public static ResponseEntity<PaymentView> toResponse(PaymentResult result) {
        return ResponseEntity.status(statusOf(result.outcome())).body(toPaymentView(result.payment(), result.replayed()));
    }

    public static ResponseEntity<RefundView> toResponse(RefundResult result) {
        return ResponseEntity.status(statusOf(result.outcome())).body(toRefundView(result.refund(), result.replayed()));
    }

    public static List<PaymentView> toPaymentViews(List<Payment> payments) {
        return payments.stream().map(payment -> toPaymentView(payment, false)).toList();
    }

    public static List<RefundView> toRefundViews(List<Refund> refunds) {
        return refunds.stream().map(refund -> toRefundView(refund, false)).toList();
    }

    public static PaymentView toPaymentView(Payment payment, boolean replayed) {
        return new PaymentView(
                payment.id(),
                payment.invoiceId(),
                payment.accountId(),
                text(payment.amount()),
                text(payment.refundedAmount()),
                payment.status().name(),
                payment.chargeId(),
                payment.failureReason(),
                payment.attempts(),
                payment.createdAt().toString(),
                payment.updatedAt().toString(),
                replayed
        );
    }

    public static RefundView toRefundView(Refund refund, boolean replayed) {
        return new RefundView(
                refund.id(),
                refund.paymentId(),
                text(refund.amount()),
                refund.status().name(),
                refund.gatewayRefundId(),
                refund.failureReason(),
                refund.createdAt().toString(),
                refund.updatedAt().toString(),
                replayed
        );
    }

    public static ReconcileView toReconcileView(ReconcileReport report) {
        return new ReconcileView(report.checked(), report.succeeded(), report.failed(), report.stillPending());
    }

    public static WebhookAckView toAckView(WebhookResult result) {
        return new WebhookAckView(result.eventId(), result.outcome().name());
    }

    private static String text(Money money) {
        return money.toString();
    }
}
