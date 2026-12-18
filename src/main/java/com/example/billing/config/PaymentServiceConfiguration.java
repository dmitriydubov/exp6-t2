package com.example.billing.config;

import com.example.billing.application.AuditService;
import com.example.billing.application.GatewayEventRepository;
import com.example.billing.application.GatewayRetry;
import com.example.billing.application.IdGenerator;
import com.example.billing.application.InvoiceGuard;
import com.example.billing.application.InvoiceRepository;
import com.example.billing.application.OutboxRepository;
import com.example.billing.application.PaymentGateway;
import com.example.billing.application.PaymentJournal;
import com.example.billing.application.PaymentLedger;
import com.example.billing.application.PaymentQueryService;
import com.example.billing.application.PaymentRepository;
import com.example.billing.application.PaymentService;
import com.example.billing.application.PaymentSettler;
import com.example.billing.application.PaymentSteps;
import com.example.billing.application.RefundRepository;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires payment services: the orchestrator without transactions, the transactional ledger of its write steps and
 * the journal of outbox events and audit entries.
 */
@Configuration
public class PaymentServiceConfiguration {

    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final IdGenerator ids;
    private final Clock clock;

    public PaymentServiceConfiguration(
            PaymentRepository payments,
            RefundRepository refunds,
            IdGenerator ids,
            Clock clock
    ) {
        this.payments = payments;
        this.refunds = refunds;
        this.ids = ids;
        this.clock = clock;
    }

    @Bean
    public PaymentJournal paymentJournal(OutboxRepository outbox, AuditService auditService) {
        return new PaymentJournal(outbox, auditService, ids, clock);
    }

    @Bean
    public PaymentLedger paymentLedger(
            InvoiceGuard invoiceGuard,
            InvoiceRepository invoices,
            GatewayEventRepository events,
            PaymentJournal journal
    ) {
        PaymentSettler settler = new PaymentSettler(invoices, payments, journal, clock);
        return new PaymentLedger(new PaymentSteps(invoiceGuard, payments, events, settler, ids, clock));
    }

    @Bean
    public PaymentService paymentService(PaymentLedger ledger, PaymentGateway gateway, GatewayRetry retry) {
        return new PaymentService(ledger, gateway, retry);
    }

    @Bean
    public PaymentQueryService paymentQueryService(InvoiceRepository invoices) {
        return new PaymentQueryService(payments, refunds, invoices);
    }
}
