package com.example.billing.config;

import com.example.billing.adapter.outbox.LoggingOutboxPublisher;
import com.example.billing.adapter.scheduling.OutboxPublicationJob;
import com.example.billing.adapter.scheduling.ReconciliationJob;
import com.example.billing.application.OutboxPublishingService;
import com.example.billing.application.OutboxRepository;
import com.example.billing.application.PaymentGateway;
import com.example.billing.application.PaymentLedger;
import com.example.billing.application.PaymentRepository;
import com.example.billing.application.ReconciliationService;
import com.example.billing.application.RefundLedger;
import com.example.billing.application.RefundRepository;
import com.example.billing.application.WebhookPayloadReader;
import com.example.billing.application.WebhookService;
import com.example.billing.application.WebhookSignatureVerifier;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Wires gateway webhooks, reconciliation, outbox publication and their background jobs.
 */
@Configuration
@EnableScheduling
@EnableConfigurationProperties({PaymentsProperties.class, OutboxProperties.class})
public class PaymentBackgroundConfiguration {

    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final Clock clock;

    public PaymentBackgroundConfiguration(PaymentRepository payments, RefundRepository refunds, Clock clock) {
        this.payments = payments;
        this.refunds = refunds;
        this.clock = clock;
    }

    @Bean
    public WebhookService webhookService(
            WebhookSignatureVerifier verifier,
            WebhookPayloadReader reader,
            PaymentLedger ledger
    ) {
        return new WebhookService(verifier, reader, ledger);
    }

    @Bean
    public ReconciliationService reconciliationService(
            PaymentLedger paymentLedger,
            RefundLedger refundLedger,
            PaymentGateway gateway,
            PaymentsProperties properties
    ) {
        return new ReconciliationService(payments, refunds, paymentLedger, refundLedger, gateway, clock,
                properties.stuckAfter());
    }

    @Bean
    public ReconciliationJob reconciliationJob(ReconciliationService reconciliation) {
        return new ReconciliationJob(reconciliation);
    }

    @Bean
    public OutboxPublishingService outboxPublishingService(OutboxRepository outbox) {
        return new OutboxPublishingService(outbox, new LoggingOutboxPublisher(), clock);
    }

    @Bean
    public OutboxPublicationJob outboxPublicationJob(OutboxPublishingService publishing) {
        return new OutboxPublicationJob(publishing);
    }
}
