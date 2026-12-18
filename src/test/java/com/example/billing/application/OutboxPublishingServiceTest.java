package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.OutboxMessage;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class OutboxPublishingServiceTest {

    @Test
    @Tag("risk-order")
    @Tag("risk-time")
    @DisplayName("AC-30: события передаются в порядке seq и отмечаются временем часов; сбой на втором останавливает партию")
    void ac30PublishesInOrderAndStopsOnFailure() {
        PaymentTestFixture fx = new PaymentTestFixture();
        for (String id : List.of("e1", "e2", "e3")) {
            fx.outbox.append(new OutboxEvent(id, "PAYMENT", "p-" + id, "PAYMENT_FAILED", Map.of("paymentId", "p-" + id),
                    PaymentTestFixture.T0));
        }
        fx.publisher.failOnCall(2);

        assertThrows(IllegalStateException.class, fx.outboxPublishing::publishPending);

        assertEquals(List.of("e1"), ids(fx.publisher.published));
        assertEquals(PaymentTestFixture.T0, fx.outbox.publishedAt("e1"));
        assertNull(fx.outbox.publishedAt("e2"));
        assertNull(fx.outbox.publishedAt("e3"));

        Instant later = Instant.parse("2027-03-10T12:00:05Z");
        fx.setNow(later);
        fx.publisher.failOnCall(0);
        fx.outboxPublishing.publishPending();

        assertEquals(List.of("e1", "e2", "e3"), ids(fx.publisher.published));
        assertEquals(List.of(1L, 2L, 3L), fx.publisher.published.stream().map(OutboxMessage::seq).toList());
        assertEquals(later, fx.outbox.publishedAt("e2"));
        assertEquals(later, fx.outbox.publishedAt("e3"));

        fx.outboxPublishing.publishPending();

        assertEquals(3, fx.publisher.published.size());
    }

    private static List<String> ids(List<OutboxMessage> messages) {
        return messages.stream().map(OutboxMessage::id).toList();
    }
}
