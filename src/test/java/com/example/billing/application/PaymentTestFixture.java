package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.Money;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import java.time.Duration;
import java.time.Instant;

/**
 * Payment, refund, webhook, reconciliation and outbox services over in-memory ports and a scripted gateway, on the
 * clock of {@link BillingTestFixture} (T0 = 2027-03-10T12:00:00Z).
 */
public final class PaymentTestFixture {

    public static final Instant T0 = Instant.parse("2027-03-10T12:00:00Z");
    public static final String SECRET = "local-dev-secret";

    public final BillingTestFixture billing = new BillingTestFixture();
    public final InMemoryPaymentRepository payments = billing.payments;
    public final InMemoryRefundRepository refunds = new InMemoryRefundRepository();
    public final InMemoryOutboxRepository outbox = new InMemoryOutboxRepository();
    public final InMemoryGatewayEventRepository gatewayEvents = new InMemoryGatewayEventRepository();
    public final FakePaymentGateway gateway = new FakePaymentGateway();
    public final RecordingPause pause = new RecordingPause();
    public final RecordingPublisher publisher = new RecordingPublisher();

    public final PaymentJournal journal;
    public final PaymentSettler paymentSettler;
    public final PaymentSteps paymentSteps;
    public final PaymentLedger paymentLedger;
    public final PaymentService paymentService;
    public final PaymentQueryService queries;
    public final RefundSettler refundSettler;
    public final RefundSteps refundSteps;
    public final RefundLedger refundLedger;
    public final RefundService refundService;
    public final WebhookSignatureVerifier verifier;
    public final ReconciliationService reconciliation;
    public final OutboxPublishingService outboxPublishing;

    private int accounts;

    public PaymentTestFixture() {
        this(new RetrySettings(3, Duration.ofMillis(200)));
    }

    public PaymentTestFixture(RetrySettings retrySettings) {
        GatewayRetry retry = new GatewayRetry(retrySettings, pause);
        journal = new PaymentJournal(outbox, billing.auditService, billing.ids, billing.clock);
        paymentSettler = new PaymentSettler(billing.invoices, payments, journal, billing.clock);
        paymentSteps = new PaymentSteps(billing.invoiceGuard, payments, gatewayEvents, paymentSettler, billing.ids,
                billing.clock);
        paymentLedger = new PaymentLedger(paymentSteps);
        paymentService = new PaymentService(paymentLedger, gateway, retry);
        queries = new PaymentQueryService(payments, refunds, billing.invoices);
        refundSettler = new RefundSettler(payments, refunds, journal, billing.clock);
        refundSteps = new RefundSteps(refunds, refundSettler, billing.ids, billing.clock);
        refundLedger = new RefundLedger(refundSteps);
        refundService = new RefundService(refundLedger, payments, gateway, retry);
        verifier = new WebhookSignatureVerifier(SECRET, Duration.ofMinutes(5), billing.clock);
        reconciliation = new ReconciliationService(payments, refunds, paymentLedger, refundLedger, gateway,
                billing.clock, Duration.ofMinutes(15));
        outboxPublishing = new OutboxPublishingService(outbox, publisher, billing.clock);
    }

    /** Invoice S of the card: plan PAY_M (60.25 per seat) for two seats from 2027-03-01, total 120.50, OPEN. */
    public Invoice openInvoice() {
        if (billing.plans.findByCode("PAY_M").isEmpty()) {
            billing.planService.create(new CreatePlanCommand("PAY_M", "Pay monthly", "GROWTH", "MONTHLY",
                    "60.25", 100L, "0.10"));
        }
        accounts++;
        Account account = billing.accountService.create(new CreateAccountCommand("org-pay-" + accounts, "Org A"));
        return billing.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PAY_M", 2, "2027-03-01")).initialInvoice();
    }

    public Invoice invoice(String id) {
        return billing.invoices.findById(id).orElseThrow();
    }

    public Payment payment(String id) {
        return payments.findById(id).orElseThrow();
    }

    public Refund refund(String id) {
        return refunds.findById(id).orElseThrow();
    }

    public PaymentResult pay(Invoice invoice, String key) {
        return paymentService.pay(new CreatePaymentCommand(invoice.id(), key));
    }

    public RefundResult refund(Payment payment, String key, String amount) {
        return refundService.refund(new CreateRefundCommand(payment.id(), key, amount));
    }

    /** A payment of the invoice the gateway has not settled: PENDING without a charge id. */
    public Payment storePendingPayment(Invoice invoice, String key) {
        Payment pending = new Payment("pay-" + key, invoice.id(), invoice.accountId(), key, invoice.total(), Money.ZERO,
                PaymentStatus.PENDING, null, null, 3, billing.clock.instant(), billing.clock.instant());
        payments.store(pending);
        return pending;
    }

    /** A refund of the payment the gateway has not settled. */
    public Refund storePendingRefund(Payment payment, String key, String amount) {
        Refund pending = new Refund("ref-" + key, payment.id(), key, Money.parse(amount), RefundStatus.PENDING, null,
                null, billing.clock.instant(), billing.clock.instant());
        refunds.store(pending);
        return pending;
    }

    public int auditCount(String entityType, String entityId, String eventType) {
        return (int) billing.auditService.listByEntity(entityType, entityId).stream()
                .filter(event -> event.eventType().equals(eventType))
                .count();
    }

    public void setNow(Instant now) {
        billing.setNow(now);
    }
}
