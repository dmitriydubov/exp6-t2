package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.gateway.JacksonWebhookPayloadReader;
import com.example.billing.domain.GatewayEvent;
import com.example.billing.domain.GatewayEventType;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class WebhookServiceTest {

    private static final long T = WebhookSigner.T0_SECONDS;
    private static final String VECTOR_BODY = "{\"eventId\":\"evt_1\",\"type\":\"charge.succeeded\",\"chargeId\":"
            + "\"ch_1\",\"merchantReference\":\"pay-1\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":null}";
    private static final String VECTOR_V1 = "d453ef16060432e0a868a51533d1470ffe5ead7d75d6c9288fefd477a508e01e";

    @Test
    @Tag("risk-input-cost")
    @DisplayName("AC-14: заголовок подписи не по формату — 401 INVALID_SIGNATURE Gateway-Signature, быстро и до разбора")
    void ac14MalformedHeaders() {
        PaymentTestFixture fx = new PaymentTestFixture();
        WebhookService service = service(fx);
        String hex = WebhookSigner.signature(Long.toString(T), VECTOR_BODY, PaymentTestFixture.SECRET);
        List<String> headers = new java.util.ArrayList<>(List.of("garbage", "t=abc,v1=" + hex, "v1=" + hex + ",t=" + T,
                "t=" + T, "t=" + T + ",v1=", "t=" + T + ", v1=" + hex, "t=" + T + ",v1=a,b",
                "t=1234567890123456789,v1=" + hex, "t=" + T + ",v1=" + "a".repeat(129), "x".repeat(4000)));
        headers.add(null);

        for (String header : headers) {
            BillingException refusal = assertTimeoutPreemptively(Duration.ofSeconds(1),
                    () -> assertThrows(BillingException.class, () -> service.receive(header, bytes("not json"))));
            assertEquals(List.of(BillingException.Kind.UNAUTHORIZED, "INVALID_SIGNATURE", "Gateway-Signature"),
                    List.of(refusal.kind(), refusal.code(), refusal.detail()), String.valueOf(header));
        }
        assertTrue(fx.gatewayEvents.events().isEmpty());
    }

    @Test
    @Tag("risk-time")
    @DisplayName("AC-14: окно подписи ±PT5M включительно; t вне окна, в том числе 999999999999999999, — STALE_SIGNATURE t")
    void ac14SignatureWindow() {
        PaymentTestFixture fx = new PaymentTestFixture();
        WebhookService service = service(fx);
        Payment pending = fx.storePendingPayment(fx.openInvoice(), "w1");
        String body = WebhookSigner.event("evt_1", "charge.succeeded", "ch_9", pending.id());

        for (long stale : new long[] {T - 301, T + 301, 999_999_999_999_999_999L}) {
            BillingException refusal = assertThrows(BillingException.class,
                    () -> service.receive(WebhookSigner.header(stale, body), bytes(body)));
            assertEquals(List.of("STALE_SIGNATURE", "t"), List.of(refusal.code(), refusal.detail()));
        }
        BillingException staleAndWrong = assertThrows(BillingException.class,
                () -> service.receive("t=" + (T - 301) + ",v1=" + "0".repeat(64), bytes(body)));
        assertEquals("STALE_SIGNATURE", staleAndWrong.code());
        assertEquals(WebhookOutcome.APPLIED, service.receive(WebhookSigner.header(T - 300, body), bytes(body)).outcome());
        String later = WebhookSigner.event("evt_2", "charge.succeeded", "ch_9", pending.id());
        assertEquals(WebhookOutcome.ALREADY_FINAL,
                service.receive(WebhookSigner.header(T + 300, later), bytes(later)).outcome());
    }

    @Test
    @DisplayName("AC-14: другой секрет, изменённое тело, v1 в верхнем регистре — 401 INVALID_SIGNATURE v1; затем та же доставка проходит")
    void ac14WrongSignatures() {
        PaymentTestFixture fx = new PaymentTestFixture();
        WebhookService service = service(fx);
        Payment pending = fx.storePendingPayment(fx.openInvoice(), "w1");
        String body = WebhookSigner.event("evt_1", "charge.succeeded", "ch_9", pending.id());
        String valid = WebhookSigner.header(T, body);
        String tampered = body.replace("ch_9", "ch_8");

        List<String[]> deliveries = List.of(
                new String[] {WebhookSigner.header(T, body, "other-secret"), body},
                new String[] {valid, tampered},
                new String[] {"t=" + T + ",v1=" + valid.substring(valid.indexOf("v1=") + 3).toUpperCase(), body});
        for (String[] delivery : deliveries) {
            BillingException refusal = assertThrows(BillingException.class,
                    () -> service.receive(delivery[0], bytes(delivery[1])));
            assertEquals(List.of("INVALID_SIGNATURE", "v1"), List.of(refusal.code(), refusal.detail()));
        }
        assertTrue(fx.gatewayEvents.events().isEmpty());
        assertEquals(PaymentStatus.PENDING, fx.payment(pending.id()).status());
        assertEquals(WebhookOutcome.APPLIED, service.receive(valid, bytes(body)).outcome());
    }

    @Test
    @DisplayName("AC-15: вектор подписи принят, вектор с изменённой цифрой v1 отвергнут; переформатированное тело — по своим байтам")
    void ac15SignatureVector() {
        PaymentTestFixture fx = new PaymentTestFixture();
        assertEquals(146, VECTOR_BODY.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(VECTOR_V1, WebhookSigner.signature(Long.toString(T), VECTOR_BODY, PaymentTestFixture.SECRET));

        fx.verifier.verify("t=" + T + ",v1=" + VECTOR_V1, bytes(VECTOR_BODY));
        BillingException changed = assertThrows(BillingException.class,
                () -> fx.verifier.verify("t=" + T + ",v1=e" + VECTOR_V1.substring(1), bytes(VECTOR_BODY)));
        assertEquals("v1", changed.detail());

        WebhookService service = service(fx);
        Payment pending = fx.storePendingPayment(fx.openInvoice(), "w1");
        String pretty = "{\n  \"type\" : \"charge.succeeded\",\n  \"eventId\" : \"evt_1\",\n  \"merchantReference\" : \""
                + pending.id() + "\",\n  \"chargeId\" : \"ch_1\",\n  \"occurredAt\" : \"2027-03-10T11:59:00Z\"\n}";
        String compact = WebhookSigner.event("evt_1", "charge.succeeded", "ch_1", pending.id());
        BillingException compactSigned = assertThrows(BillingException.class,
                () -> service.receive(WebhookSigner.header(T, compact), bytes(pretty)));
        assertEquals("v1", compactSigned.detail());
        assertEquals(WebhookOutcome.APPLIED, service.receive(WebhookSigner.header(T, pretty), bytes(pretty)).outcome());
    }

    @Test
    @Tag("risk-storage")
    @Tag("risk-input-cost")
    @DisplayName("AC-16: тело не объект — body; первое отсутствующее или пустое поле по порядку; неверные type и occurredAt; длинный eventId")
    void ac16BodyValidation() {
        PaymentTestFixture fx = new PaymentTestFixture();
        WebhookService service = service(fx);
        Map<String, String> cases = new java.util.LinkedHashMap<>();
        cases.put("not json", "body");
        cases.put("[]", "body");
        cases.put("", "body");
        cases.put("null", "body");
        cases.put("{}", "eventId");
        cases.put("{\"eventId\":\"\",\"type\":\"charge.refunded\"}", "eventId");
        cases.put("{\"eventId\":\"e\",\"type\":\"  \"}", "type");
        cases.put("{\"eventId\":\"e\",\"type\":\"charge.refunded\"}", "type");
        cases.put("{\"eventId\":\"e\",\"type\":\"charge.succeeded\"}", "chargeId");
        cases.put("{\"eventId\":\"e\",\"type\":\"charge.succeeded\",\"chargeId\":\"c\"}", "merchantReference");
        cases.put("{\"eventId\":\"e\",\"type\":\"charge.succeeded\",\"chargeId\":\"c\",\"merchantReference\":\"m\"}",
                "occurredAt");
        cases.put(withField("occurredAt", "2027-03-10"), "occurredAt");
        cases.put(withField("occurredAt", "2".repeat(10_000)), "occurredAt");
        cases.put(withField("eventId", "e".repeat(201)), "eventId");
        cases.put(withField("declineCode", "d".repeat(201)), "declineCode");

        cases.forEach((body, field) -> {
            BillingException invalid = assertThrows(BillingException.class,
                    () -> service.receive(WebhookSigner.header(T, body), bytes(body)), body);
            assertEquals(List.of("VALIDATION", field), List.of(invalid.code(), invalid.detail()), body);
        });
        BillingException noBody = assertThrows(BillingException.class,
                () -> service.receive(WebhookSigner.header(T, ""), null));
        assertEquals("body", noBody.detail());
        assertTrue(fx.gatewayEvents.events().isEmpty());
    }

    @Test
    @DisplayName("AC-16: declineCode отсутствует, null, пустой или до 200 символов — событие принимается, поля обрезаются")
    void ac16OptionalDeclineCode() {
        PaymentTestFixture fx = new PaymentTestFixture();
        WebhookService service = service(fx);
        String[] bodies = {withField("eventId", " evt-a "), withField("declineCode", "").replace("evt_1", "evt-b"),
                withField("declineCode", "   ").replace("evt_1", "evt-c"),
                withField("declineCode", "d".repeat(200)).replace("evt_1", "evt-d")};
        for (String body : bodies) {
            assertEquals(WebhookOutcome.UNKNOWN_PAYMENT, service.receive(WebhookSigner.header(T, body), bytes(body))
                    .outcome());
        }
        GatewayEvent trimmed = fx.gatewayEvents.events().get("evt-a");
        assertEquals(new GatewayEvent("evt-a", GatewayEventType.CHARGE_SUCCEEDED, "ch_1", "unknown-1",
                Instant.parse("2027-03-10T11:59:00Z"), null), trimmed);
        assertNull(fx.gatewayEvents.events().get("evt-b").declineCode());
        assertNull(fx.gatewayEvents.events().get("evt-c").declineCode());
        assertEquals("d".repeat(200), fx.gatewayEvents.events().get("evt-d").declineCode());
        assertEquals(PaymentTestFixture.T0, fx.gatewayEvents.receivedAt("evt-a"));
    }

    @Test
    @Tag("risk-atomicity")
    @Tag("risk-time")
    @DisplayName("AC-17: charge.succeeded — APPLIED, платёж SUCCEEDED с chargeId события, счёт PAID с paidAt = occurredAt")
    void ac17SucceededEventPaysInvoice() {
        PaymentTestFixture fx = new PaymentTestFixture();
        WebhookService service = service(fx);
        Invoice invoice = fx.openInvoice();
        Payment pending = fx.storePendingPayment(invoice, "w1");
        String body = WebhookSigner.event("evt_1", "charge.succeeded", "ch_9", pending.id());

        WebhookResult result = service.receive(WebhookSigner.header(T, body), bytes(body));

        assertEquals(new WebhookResult("evt_1", WebhookOutcome.APPLIED), result);
        Payment paid = fx.payment(pending.id());
        assertEquals(List.of(PaymentStatus.SUCCEEDED, "ch_9", PaymentTestFixture.T0, 3),
                List.of(paid.status(), paid.chargeId(), paid.updatedAt(), paid.attempts()));
        Instant occurredAt = Instant.parse("2027-03-10T11:59:00Z");
        assertEquals(List.of(InvoiceStatus.PAID, occurredAt),
                List.of(fx.invoice(invoice.id()).status(), fx.invoice(invoice.id()).paidAt()));
        assertEquals("2027-03-10T11:59:00Z", fx.outbox.eventsOfType("INVOICE_PAID").get(0).payload().get("paidAt"));
        assertEquals(1, fx.auditCount("PAYMENT", pending.id(), "PAYMENT_SUCCEEDED"));
        assertEquals(1, fx.auditCount("INVOICE", invoice.id(), "INVOICE_PAID"));
    }

    @Test
    @DisplayName("AC-17: charge.declined — APPLIED, платёж FAILED DECLINED:card_declined, счёт OPEN, outbox PAYMENT_FAILED")
    void ac17DeclinedEventFailsPayment() {
        PaymentTestFixture fx = new PaymentTestFixture();
        WebhookService service = service(fx);
        Invoice invoice = fx.openInvoice();
        Payment pending = fx.storePendingPayment(invoice, "w1");
        String body = WebhookSigner.event("evt_1", "charge.declined", "ch_9", pending.id())
                .replace("\"declineCode\":null", "\"declineCode\":\"card_declined\"");

        assertEquals(WebhookOutcome.APPLIED, service.receive(WebhookSigner.header(T, body), bytes(body)).outcome());

        Payment failed = fx.payment(pending.id());
        assertEquals(List.of(PaymentStatus.FAILED, "ch_9", "DECLINED:card_declined"),
                List.of(failed.status(), failed.chargeId(), failed.failureReason()));
        assertEquals(InvoiceStatus.OPEN, fx.invoice(invoice.id()).status());
        assertEquals(1, fx.outbox.eventsOfType("PAYMENT_FAILED").size());
        assertTrue(fx.outbox.eventsOfType("INVOICE_PAID").isEmpty());
    }

    @Test
    @Tag("risk-replay")
    @Tag("risk-state")
    @DisplayName("AC-18: повтор evt_1 — DUPLICATE; неизвестный платёж — UNKNOWN_PAYMENT; закрытый — ALREADY_FINAL; повторы — DUPLICATE")
    void ac18DuplicatesUnknownAndFinal() {
        PaymentTestFixture fx = new PaymentTestFixture();
        WebhookService service = service(fx);
        Invoice invoice = fx.openInvoice();
        Payment pending = fx.storePendingPayment(invoice, "w1");
        String first = WebhookSigner.event("evt_1", "charge.succeeded", "ch_9", pending.id());
        service.receive(WebhookSigner.header(T, first), bytes(first));
        Payment settled = fx.payment(pending.id());
        int events = fx.outbox.events().size();
        String unknown = WebhookSigner.event("evt_2", "charge.succeeded", "ch_9", "unknown-1");
        String closed = WebhookSigner.event("evt_3", "charge.declined", "ch_8", pending.id());

        assertEquals(WebhookOutcome.DUPLICATE, deliver(service, first));
        assertEquals(WebhookOutcome.UNKNOWN_PAYMENT, deliver(service, unknown));
        assertEquals(WebhookOutcome.DUPLICATE, deliver(service, unknown));
        assertEquals(WebhookOutcome.ALREADY_FINAL, deliver(service, closed));
        assertEquals(WebhookOutcome.DUPLICATE, deliver(service, closed));

        assertEquals(settled, fx.payment(pending.id()));
        assertEquals(events, fx.outbox.events().size());
        assertEquals(1, fx.auditCount("PAYMENT", pending.id(), "PAYMENT_SUCCEEDED"));
        assertEquals(3, fx.gatewayEvents.events().size());
    }

    @Test
    @Tag("risk-state")
    @DisplayName("AC-19: успех по платежу счёта, который уже не OPEN, не пишет второе INVOICE_PAID")
    void ac19NoSecondInvoicePaidForClosedInvoice() {
        PaymentTestFixture fx = new PaymentTestFixture();
        WebhookService service = service(fx);
        Invoice invoice = fx.openInvoice();
        fx.billing.invoiceService.pay(invoice.id());
        Payment pending = fx.storePendingPayment(invoice, "w1");
        String body = WebhookSigner.event("evt_1", "charge.succeeded", "ch_9", pending.id());

        assertEquals(WebhookOutcome.APPLIED, deliver(service, body));

        assertEquals(PaymentStatus.SUCCEEDED, fx.payment(pending.id()).status());
        assertTrue(fx.outbox.eventsOfType("INVOICE_PAID").isEmpty());
        assertEquals(1, fx.auditCount("INVOICE", invoice.id(), "INVOICE_PAID"));
        assertFalse(fx.invoice(invoice.id()).paidAt().equals(Instant.parse("2027-03-10T11:59:00Z")));
    }

    @Test
    @DisplayName("AC-41: тексты отказов подписи не содержат секрет и подпись")
    void ac41RefusalsCarryOnlyCodeAndField() {
        PaymentTestFixture fx = new PaymentTestFixture();
        String header = WebhookSigner.header(T, VECTOR_BODY, "other-secret");

        BillingException refusal = assertThrows(BillingException.class,
                () -> fx.verifier.verify(header, bytes(VECTOR_BODY)));

        assertEquals("INVALID_SIGNATURE: v1", refusal.getMessage());
        assertNull(refusal.getCause());
        assertFalse(refusal.getMessage().contains(PaymentTestFixture.SECRET));
    }

    private static WebhookOutcome deliver(WebhookService service, String body) {
        return service.receive(WebhookSigner.header(T, body), bytes(body)).outcome();
    }

    private static String withField(String field, String value) {
        return WebhookSigner.event("evt_1", "charge.succeeded", "ch_1", "unknown-1")
                .replaceFirst("\"" + field + "\":(\"[^\"]*\"|null)", "\"" + field + "\":\"" + value + "\"");
    }

    private static byte[] bytes(String body) {
        return body.getBytes(StandardCharsets.UTF_8);
    }

    private static WebhookService service(PaymentTestFixture fx) {
        return new WebhookService(fx.verifier, new JacksonWebhookPayloadReader(JsonMapper.builder().build()),
                fx.paymentLedger);
    }
}
