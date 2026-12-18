package com.example.billing.adapter.scheduling;

import com.example.billing.application.ReconciliationService;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Background reconciliation of stuck payments and refunds; the first run starts one interval after startup.
 */
public class ReconciliationJob {

    private final ReconciliationService reconciliation;

    public ReconciliationJob(ReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @Scheduled(
            fixedDelayString = "${billing.payments.reconcile-interval}",
            initialDelayString = "${billing.payments.reconcile-interval}"
    )
    public void reconcile() {
        reconciliation.reconcile();
    }
}
