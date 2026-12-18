package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.application.WebhookSigner;
import com.example.billing.support.ApiClient.Reply;
import com.example.billing.support.GatewayStub;
import com.example.billing.support.PaymentScenario.InvoiceRef;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Signed gateway webhooks through HTTP: signature, body validation, deduplication and parallel deliveries.
 */
class WebhookIntegrationTest extends PaymentIntegrationSupport {

    @Test
    @Tag("risk-input-cost")
    @Tag("risk-time")
    @DisplayName("AC-14: заголовки не по формату, устаревший t и чужая подпись — 401; после отказов та же доставка APPLIED")
    void ac14SignatureRefusals() {
        String payment = pendingPayment(openInvoice(), "pay-1");
        String body = WebhookSigner.event("evt_1", "charge.succeeded", "ch_9", payment);
        String hex = WebhookSigner.signature(Long.toString(T0_SECONDS), body, "local-dev-secret");

        for (String header : new String[] {null, "garbage", "t=abc,v1=" + hex, "v1=" + hex + ",t=" + T0_SECONDS,
                "t=" + T0_SECONDS, "t=" + T0_SECONDS + ",v1=", "t=" + T0_SECONDS + ", v1=" + hex}) {
            assertEquals("401 INVALID_SIGNATURE Gateway-Signature", refusal(api.webhook(body, header)));
        }
        for (long stale : new long[] {T0_SECONDS - 301, T0_SECONDS + 301, 999_999_999_999_999_999L}) {
            assertEquals("401 STALE_SIGNATURE t", refusal(deliver(body, stale)));
        }
        assertEquals("401 INVALID_SIGNATURE v1",
                refusal(api.webhook(body, WebhookSigner.header(T0_SECONDS, body, "other-secret"))));
        assertEquals("401 INVALID_SIGNATURE v1",
                refusal(api.webhook(body.replace("ch_9", "ch_8"), WebhookSigner.header(T0_SECONDS, body))));
        assertEquals("401 INVALID_SIGNATURE v1", refusal(api.webhook(body, "t=" + T0_SECONDS + ",v1=" + hex.toUpperCase())));
        assertEquals("401 STALE_SIGNATURE t", refusal(api.webhook(body, "t=" + (T0_SECONDS - 301) + ",v1=" + hex)));
        assertEquals("401 INVALID_SIGNATURE Gateway-Signature", refusal(api.webhook("not json", null)));
        Reply longHeader = api.webhook(body, "t=" + "1".repeat(4000));
        assertEquals("401 INVALID_SIGNATURE Gateway-Signature", refusal(longHeader));
        assertTrue(longHeader.elapsed().compareTo(Duration.ofSeconds(1)) < 0);
        assertEquals(0, count("payment_gateway_events"));
        assertEquals("PENDING", api.get("/api/payments/" + payment).text("status"));

        assertEquals("APPLIED", deliver(body, T0_SECONDS - 300).text("outcome"));
        String later = WebhookSigner.event("evt_2", "charge.succeeded", "ch_9", payment);
        assertEquals("ALREADY_FINAL", deliver(later, T0_SECONDS + 300).text("outcome"));
    }

    @Test
    @DisplayName("AC-15: тело с пробелами и другим порядком ключей подписано как есть — APPLIED; подпись сжатого вида — 401 v1")
    void ac15SignatureOverRawBytes() {
        String payment = pendingPayment(openInvoice(), "pay-1");
        String pretty = "{\n  \"type\" : \"charge.succeeded\",\n  \"eventId\" : \"evt_1\",\n  \"merchantReference\" : \""
                + payment + "\",\n  \"chargeId\" : \"ch_1\",\n  \"occurredAt\" : \"2027-03-10T11:59:00Z\"\n}";
        String compact = WebhookSigner.event("evt_1", "charge.succeeded", "ch_1", payment);

        assertEquals("401 INVALID_SIGNATURE v1", refusal(api.webhook(pretty, WebhookSigner.header(T0_SECONDS, compact))));
        Reply applied = deliver(pretty, T0_SECONDS);

        assertEquals(List.of(200, "evt_1", "APPLIED"),
                List.of(applied.status(), applied.text("eventId"), applied.text("outcome")));
    }

    @Test
    @Tag("risk-storage")
    @Tag("risk-input-cost")
    @DisplayName("AC-16: тело не объект, отсутствующие поля, неверные type и occurredAt, eventId из 201 символа — 400; событие не сохранено")
    void ac16InvalidBodies() {
        String[][] cases = {
                {"not json", "body"}, {"[]", "body"}, {"", "body"},
                {"{\"eventId\":\"e1\"}", "type"},
                {WebhookSigner.event("e1", "charge.refunded", "ch_1", "p1"), "type"},
                {WebhookSigner.event("e1", "charge.succeeded", "ch_1", "p1").replace("2027-03-10T11:59:00Z",
                        "2027-03-10"), "occurredAt"},
                {WebhookSigner.event("e1", "charge.succeeded", "ch_1", "p1").replace("2027-03-10T11:59:00Z",
                        "2".repeat(10_000)), "occurredAt"},
                {WebhookSigner.event("e".repeat(201), "charge.succeeded", "ch_1", "p1"), "eventId"},
                {WebhookSigner.event("e1", "charge.succeeded", "", "p1"), "chargeId"}};

        for (String[] invalid : cases) {
            assertEquals("400 VALIDATION " + invalid[1], refusal(deliver(invalid[0], T0_SECONDS)), invalid[0]);
        }
        assertEquals(0, count("payment_gateway_events"));
        assertEquals("UNKNOWN_PAYMENT", deliver(WebhookSigner.event("e1", "charge.succeeded", "ch_1", "p1"), T0_SECONDS)
                .text("outcome"));
    }

    @Test
    @Tag("risk-atomicity")
    @DisplayName("AC-17: charge.succeeded по платежу PENDING — APPLIED, SUCCEEDED с ch_9, счёт PAID с paidAt события")
    void ac17SucceededEvent() {
        InvoiceRef invoice = openInvoice();
        GATEWAY.always(GatewayStub.CHARGE,
                GatewayStub.Reply.of(201, "{\"chargeId\":\"ch_2\",\"status\":\"PENDING\",\"declineCode\":null}"));
        String payment = pay(invoice, "pay-1").text("id");
        String body = WebhookSigner.event("evt_1", "charge.succeeded", "ch_9", payment);

        Reply applied = deliver(body, T0_SECONDS);

        assertEquals(JSON.readTree("{\"eventId\":\"evt_1\",\"outcome\":\"APPLIED\"}"), applied.json());
        Reply paid = api.get("/api/payments/" + payment);
        assertEquals(List.of("SUCCEEDED", "ch_9", "2027-03-10T12:00:00Z"),
                List.of(paid.text("status"), paid.text("chargeId"), paid.text("updatedAt")));
        Reply invoiceView = api.get("/api/invoices/" + invoice.id());
        assertEquals(List.of("PAID", "2027-03-10T11:59:00Z"), List.of(invoiceView.text("status"),
                invoiceView.text("paidAt")));
        assertEquals("2027-03-10T11:59:00Z", payloadOf(outbox("INVOICE_PAID").get(0)).get("paidAt").asString());
        assertEquals(List.of("PAYMENT_SUCCEEDED"), auditTypes("PAYMENT", payment));
        assertEquals(List.of("INVOICE_ISSUED", "INVOICE_PAID"), auditTypes("INVOICE", invoice.id()));
    }

    @Test
    @DisplayName("AC-17: charge.declined с card_declined — APPLIED, платёж FAILED, счёт OPEN, outbox PAYMENT_FAILED")
    void ac17DeclinedEvent() {
        InvoiceRef invoice = openInvoice();
        String payment = pendingPayment(invoice, "pay-1");
        String body = WebhookSigner.event("evt_1", "charge.declined", "ch_9", payment)
                .replace("\"declineCode\":null", "\"declineCode\":\"card_declined\"");

        assertEquals("APPLIED", deliver(body, T0_SECONDS).text("outcome"));

        Reply failed = api.get("/api/payments/" + payment);
        assertEquals(List.of("FAILED", "DECLINED:card_declined", "ch_9"), List.of(failed.text("status"),
                failed.text("failureReason"), failed.text("chargeId")));
        assertEquals("OPEN", api.get("/api/invoices/" + invoice.id()).text("status"));
        assertEquals("DECLINED:card_declined", payloadOf(outbox("PAYMENT_FAILED").get(0)).get("reason").asString());
    }

    @Test
    @Tag("risk-replay")
    @Tag("risk-state")
    @DisplayName("AC-18: повтор evt_1 — DUPLICATE; неизвестный платёж и закрытый платёж, их повторы — DUPLICATE")
    void ac18Deduplication() {
        InvoiceRef invoice = openInvoice();
        String payment = pendingPayment(invoice, "pay-1");
        String first = WebhookSigner.event("evt_1", "charge.succeeded", "ch_9", payment);
        deliver(first, T0_SECONDS);
        long outboxRows = count("outbox_events");
        long auditRows = count("audit_events");
        String unknown = WebhookSigner.event("evt_2", "charge.succeeded", "ch_9", "unknown-1");
        String closed = WebhookSigner.event("evt_3", "charge.declined", "ch_8", payment);

        assertEquals(List.of("DUPLICATE", "UNKNOWN_PAYMENT", "DUPLICATE", "ALREADY_FINAL", "DUPLICATE"), List.of(
                deliver(first, T0_SECONDS).text("outcome"), deliver(unknown, T0_SECONDS).text("outcome"),
                deliver(unknown, T0_SECONDS).text("outcome"), deliver(closed, T0_SECONDS).text("outcome"),
                deliver(closed, T0_SECONDS).text("outcome")));
        assertEquals(List.of("SUCCEEDED", "ch_9"), List.of(api.get("/api/payments/" + payment).text("status"),
                api.get("/api/payments/" + payment).text("chargeId")));
        assertEquals(outboxRows, count("outbox_events"));
        assertEquals(auditRows, count("audit_events"));
        assertEquals(3, count("payment_gateway_events"));
    }

    @Test
    @Tag("risk-race")
    @Tag("risk-replay")
    @DisplayName("AC-19: 10 одинаковых и 10 разных параллельных доставок — один APPLIED, одна строка INVOICE_PAID, без 5xx")
    void ac19ParallelDeliveries() throws Exception {
        InvoiceRef same = openInvoice();
        String samePayment = pendingPayment(same, "pay-1");
        String body = WebhookSigner.event("evt_1", "charge.succeeded", "ch_9", samePayment);
        List<String> identical = outcomes(deliverTogether(List.of(body, body, body, body, body, body, body, body,
                body, body)));

        InvoiceRef distinct = openInvoice();
        String distinctPayment = pendingPayment(distinct, "pay-1");
        List<String> bodies = new ArrayList<>();
        for (int index = 0; index < 10; index++) {
            bodies.add(WebhookSigner.event("evt-d-" + index, "charge.succeeded", "ch_9", distinctPayment));
        }
        List<String> different = outcomes(deliverTogether(bodies));

        assertEquals(1, identical.stream().filter("APPLIED"::equals).count(), identical::toString);
        assertEquals(9, identical.stream().filter("DUPLICATE"::equals).count(), identical::toString);
        assertEquals(1, different.stream().filter("APPLIED"::equals).count(), different::toString);
        assertEquals(9, different.stream().filter("ALREADY_FINAL"::equals).count(), different::toString);
        for (InvoiceRef invoice : List.of(same, distinct)) {
            assertEquals(1, outbox("INVOICE_PAID").stream()
                    .filter(row -> invoice.id().equals(row.get("aggregate_id"))).count());
        }
        assertEquals(List.of("PAYMENT_SUCCEEDED"), auditTypes("PAYMENT", samePayment));
        assertEquals(List.of("PAYMENT_SUCCEEDED"), auditTypes("PAYMENT", distinctPayment));
    }

    @Test
    @Tag("risk-race")
    @DisplayName("AC-19: вебхук и сверка одновременно, 5 прогонов — статус меняется один раз, одно INVOICE_PAID")
    void ac19WebhookRacesReconciliation() throws Exception {
        GATEWAY.always(GatewayStub.CHARGE_STATUS,
                GatewayStub.Reply.of(200, "{\"chargeId\":\"ch_7\",\"status\":\"SUCCEEDED\",\"declineCode\":null}"));
        for (int round = 0; round < 5; round++) {
            clock.set(T0);
            InvoiceRef invoice = openInvoice();
            String payment = pendingPayment(invoice, "pay-" + round);
            clock.set(T0.plus(Duration.ofMinutes(15)));
            String body = WebhookSigner.event("evt-r-" + round, "charge.succeeded", "ch_9", payment);
            long signedAt = T0_SECONDS + Duration.ofMinutes(15).toSeconds();

            List<Reply> replies = together(List.of(() -> deliver(body, signedAt),
                    () -> api.post("/api/payments/reconcile", "")));

            assertTrue(replies.stream().allMatch(reply -> reply.status() == 200), replies::toString);
            assertEquals("SUCCEEDED", api.get("/api/payments/" + payment).text("status"));
            assertEquals(1, outbox("INVOICE_PAID").stream()
                    .filter(row -> invoice.id().equals(row.get("aggregate_id"))).count());
            assertEquals(List.of("PAYMENT_SUCCEEDED"), auditTypes("PAYMENT", payment));
        }
    }

    private List<Reply> deliverTogether(List<String> bodies) throws Exception {
        List<Callable<Reply>> calls = new ArrayList<>();
        for (String body : bodies) {
            calls.add(() -> deliver(body, T0_SECONDS));
        }
        return together(calls);
    }

    private static List<Reply> together(List<Callable<Reply>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Reply>> futures = new ArrayList<>();
            for (Callable<Reply> call : calls) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            List<Reply> replies = new ArrayList<>();
            for (Future<Reply> future : futures) {
                Reply reply = future.get(30, TimeUnit.SECONDS);
                assertTrue(reply.status() < 500, () -> reply.status() + " " + reply.json());
                replies.add(reply);
            }
            return replies;
        } finally {
            pool.shutdownNow();
        }
    }

    private static List<String> outcomes(List<Reply> replies) {
        return replies.stream().map(reply -> reply.text("outcome")).toList();
    }

    private static String refusal(Reply reply) {
        return reply.status() + " " + reply.error();
    }
}
