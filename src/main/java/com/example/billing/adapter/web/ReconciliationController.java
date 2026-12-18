package com.example.billing.adapter.web;

import com.example.billing.adapter.web.PaymentApiViews.ReconcileView;
import com.example.billing.application.ReconciliationService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoint for an on-demand reconciliation run of stuck payments and refunds.
 */
@RestController
public class ReconciliationController {

    private final ReconciliationService reconciliation;

    public ReconciliationController(ReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @PostMapping("/api/payments/reconcile")
    public ReconcileView reconcile() {
        return PaymentViewMapper.toReconcileView(reconciliation.reconcile());
    }
}
