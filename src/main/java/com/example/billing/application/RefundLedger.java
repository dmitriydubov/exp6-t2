package com.example.billing.application;

import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundDraft;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transaction boundary of the refund write steps: every method is one short database transaction without gateway
 * calls; the services call it between gateway calls.
 */
public class RefundLedger {

    private final RefundSteps steps;

    public RefundLedger(RefundSteps steps) {
        this.steps = steps;
    }

    @Transactional
    public RefundResult open(RefundDraft draft) {
        return steps.open(draft);
    }

    @Transactional
    public Refund recordRefund(String refundId, GatewayReply<RefundReply> reply) {
        return steps.recordRefund(refundId, reply);
    }

    @Transactional
    public SettlementEffect recordLookup(String refundId, GatewayReply<RefundReply> reply) {
        return steps.recordLookup(refundId, reply);
    }
}
