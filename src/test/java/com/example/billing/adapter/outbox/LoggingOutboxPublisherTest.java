package com.example.billing.adapter.outbox;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.OutboxMessage;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class LoggingOutboxPublisherTest {

    @Test
    @DisplayName("AC-30: адаптер публикации пишет строку лога с id, seq, eventType, агрегатом и payload события")
    void ac30PublisherLogsEvent(CapturedOutput output) {
        OutboxMessage message = new OutboxMessage("evt-id-1", 42L, "INVOICE", "inv-1", "INVOICE_PAID",
                "{\"invoiceId\":\"inv-1\",\"amount\":\"120.50\"}", Instant.parse("2027-03-10T12:00:00Z"));

        new LoggingOutboxPublisher().publish(message);

        assertTrue(output.getOut().contains("outbox event id=evt-id-1 seq=42 eventType=INVOICE_PAID "
                + "aggregateType=INVOICE aggregateId=inv-1 payload={\"invoiceId\":\"inv-1\",\"amount\":\"120.50\"}"),
                output.getOut());
    }
}
