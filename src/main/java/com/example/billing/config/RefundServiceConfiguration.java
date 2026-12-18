package com.example.billing.config;

import com.example.billing.application.GatewayRetry;
import com.example.billing.application.IdGenerator;
import com.example.billing.application.PaymentGateway;
import com.example.billing.application.PaymentJournal;
import com.example.billing.application.PaymentRepository;
import com.example.billing.application.RefundLedger;
import com.example.billing.application.RefundRepository;
import com.example.billing.application.RefundService;
import com.example.billing.application.RefundSettler;
import com.example.billing.application.RefundSteps;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires refund services: the orchestrator without transactions and the transactional ledger of its write steps.
 */
@Configuration
public class RefundServiceConfiguration {

    private final Clock clock;

    public RefundServiceConfiguration(Clock clock) {
        this.clock = clock;
    }

    @Bean
    public RefundLedger refundLedger(
            PaymentRepository payments,
            RefundRepository refunds,
            PaymentJournal journal,
            IdGenerator ids
    ) {
        RefundSettler settler = new RefundSettler(payments, refunds, journal, clock);
        return new RefundLedger(new RefundSteps(refunds, settler, ids, clock));
    }

    @Bean
    public RefundService refundService(
            RefundLedger ledger,
            PaymentRepository payments,
            PaymentGateway gateway,
            GatewayRetry retry
    ) {
        return new RefundService(ledger, payments, gateway, retry);
    }
}
