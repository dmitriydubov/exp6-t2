package com.example.billing.application;

import java.util.Collections;
import java.util.List;

/**
 * Counters of one reconciliation run: records checked, settled by this run, and left pending.
 */
public record ReconcileReport(
        int checked,
        int succeeded,
        int failed,
        int stillPending
) {

    public static ReconcileReport of(List<SettlementEffect> effects) {
        return new ReconcileReport(
                effects.size(),
                Collections.frequency(effects, SettlementEffect.SUCCEEDED),
                Collections.frequency(effects, SettlementEffect.FAILED),
                Collections.frequency(effects, SettlementEffect.STILL_PENDING)
        );
    }
}
