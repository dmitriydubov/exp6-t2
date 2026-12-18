package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class GatewayEventTypeTest {

    @Test
    @DisplayName("AC-16: тип события вебхука — только charge.succeeded и charge.declined по имени провода")
    void ac16WireNames() {
        assertEquals(List.of("charge.succeeded", "charge.declined"),
                List.of(GatewayEventType.CHARGE_SUCCEEDED.wireName(), GatewayEventType.CHARGE_DECLINED.wireName()));
        assertEquals(Optional.of(GatewayEventType.CHARGE_DECLINED), GatewayEventType.fromWireName("charge.declined"));
        assertEquals(Optional.empty(), GatewayEventType.fromWireName("charge.refunded"));
        assertEquals(Optional.empty(), GatewayEventType.fromWireName("CHARGE_SUCCEEDED"));
    }
}
