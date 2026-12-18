package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.billing.adapter.gateway.JacksonWebhookPayloadReader;
import com.example.billing.adapter.outbox.LoggingOutboxPublisher;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class SecretLeakTest {

    @Test
    @DisplayName("AC-41: секрет и заголовок подписи не попадают в вывод, тексты отказов, ответы, аудит и outbox")
    void ac41SecretAndSignatureStayInside(CapturedOutput output) {
        PaymentTestFixture fx = new PaymentTestFixture();
        Payment pending = fx.storePendingPayment(fx.openInvoice(), "w1");
        WebhookService service = new WebhookService(fx.verifier,
                new JacksonWebhookPayloadReader(JsonMapper.builder().build()), fx.paymentLedger);
        String body = WebhookSigner.event("evt_1", "charge.succeeded", "ch_9", pending.id());
        String header = WebhookSigner.header(WebhookSigner.T0_SECONDS, body);
        String signature = header.substring(header.indexOf("v1=") + 3);
        List<String> texts = new ArrayList<>();

        for (String wrong : List.of(header.replace("v1=", "v1=0"), "garbage " + signature,
                "t=" + (WebhookSigner.T0_SECONDS - 400) + ",v1=" + signature)) {
            BillingException refusal = assertThrows(BillingException.class,
                    () -> service.receive(wrong, body.getBytes(StandardCharsets.UTF_8)));
            texts.add(refusal.getMessage());
            texts.add(refusal.detail());
        }
        WebhookResult applied = service.receive(header, body.getBytes(StandardCharsets.UTF_8));
        texts.add(applied.toString());
        fx.outboxPublishing.publishPending();
        LoggingOutboxPublisher log = new LoggingOutboxPublisher();
        fx.publisher.published.forEach(log::publish);
        fx.outbox.events().stream().map(OutboxEvent::toString).forEach(texts::add);
        fx.billing.auditService.listByEntity("PAYMENT", pending.id()).forEach(event -> texts.add(event.toString()));
        texts.add(fx.verifier.toString());
        texts.add(output.getAll());

        assertEquals(WebhookOutcome.APPLIED, applied.outcome());
        for (String text : texts) {
            assertFalse(text.contains(PaymentTestFixture.SECRET), text);
            assertFalse(text.contains(signature), text);
        }
    }
}
