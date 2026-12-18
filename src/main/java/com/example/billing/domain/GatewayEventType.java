package com.example.billing.domain;

import java.util.Arrays;
import java.util.Optional;

/**
 * Charge outcome notifications the payment gateway delivers by webhook, with their wire names.
 */
public enum GatewayEventType {
    CHARGE_SUCCEEDED("charge.succeeded"),
    CHARGE_DECLINED("charge.declined");

    private final String wireName;

    GatewayEventType(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static Optional<GatewayEventType> fromWireName(String raw) {
        return Arrays.stream(values()).filter(type -> type.wireName.equals(raw)).findFirst();
    }
}
