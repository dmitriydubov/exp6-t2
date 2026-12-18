package com.example.billing.adapter.web;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.support.ApiClient.Reply;
import com.example.billing.support.GatewayStub;
import com.example.billing.support.PaymentScenario.InvoiceRef;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Reconciliation of stuck payments and refunds through {@code POST /api/payments/reconcile}; the background run is an
 * hour away, read timeout 0.3 s.
 */
@TestPropertySource(properties = "billing.gateway.read-timeout=PT0.3S")
class ReconciliationIntegrationTest extends PaymentIntegrationSupport {

    private static final Instant JUST_BEFORE = Instant.parse("2027-03-10T12:14:59Z");
    private static final Instant THRESHOLD = Instant.parse("2027-03-10T12:15:00Z");

    @Test
    @Tag("risk-time")
    @DisplayName("AC-20: за секунду до порога — все счётчики 0 и вызовов статуса нет")
    void ac20NothingBeforeThreshold() {
        pendingPayment(openInvoice(), "pay-1");
        clock.set(JUST_BEFORE);

        assertEquals(counters(0, 0, 0, 0), reconcile().json());
        assertEquals(0, GATEWAY.requests(GatewayStub.CHARGE_STATUS).size());
    }

    @Test
    @Tag("risk-time")
    @Tag("risk-atomicity")
    @DisplayName("AC-20: на пороге 200 SUCCEEDED ch_7 — succeeded 1, счёт PAID с paidAt 12:15, outbox INVOICE_PAID, аудит")
    void ac20Succeeded() {
        InvoiceRef invoice = openInvoice();
        String payment = pendingPayment(invoice, "pay-1");
        clock.set(THRESHOLD);
        lookupReplies(GatewayStub.Reply.of(200, "{\"chargeId\":\"ch_7\",\"status\":\"SUCCEEDED\",\"declineCode\":null}"));

        assertEquals(counters(1, 1, 0, 0), reconcile().json());

        assertEquals(List.of("SUCCEEDED", "ch_7"), List.of(api.get("/api/payments/" + payment).text("status"),
                api.get("/api/payments/" + payment).text("chargeId")));
        assertEquals(List.of("PAID", "2027-03-10T12:15:00Z"), List.of(api.get("/api/invoices/" + invoice.id())
                .text("status"), api.get("/api/invoices/" + invoice.id()).text("paidAt")));
        assertEquals(1, outbox("INVOICE_PAID").size());
        assertEquals(List.of("PAYMENT_SUCCEEDED"), auditTypes("PAYMENT", payment));
        assertEquals("merchantReference=" + payment, GATEWAY.requests(GatewayStub.CHARGE_STATUS).get(0).query());
    }

    @Test
    @DisplayName("AC-20: 200 DECLINED — failed 1 и DECLINED:<код>; 404 — failed 1 и NOT_CHARGED; outbox PAYMENT_FAILED")
    void ac20DeclinedAndNotCharged() {
        String declined = pendingPayment(openInvoice(), "pay-1");
        clock.set(THRESHOLD);
        lookupReplies(GatewayStub.Reply.of(200, "{\"chargeId\":\"ch_7\",\"status\":\"DECLINED\","
                + "\"declineCode\":\"do_not_honor\"}"));

        assertEquals(counters(1, 0, 1, 0), reconcile().json());
        assertEquals("DECLINED:do_not_honor", api.get("/api/payments/" + declined).text("failureReason"));

        clock.set(T0);
        String missing = pendingPayment(openInvoice(), "pay-2");
        clock.set(THRESHOLD);
        lookupReplies(GatewayStub.Reply.of(404, ""));

        assertEquals(counters(1, 0, 1, 0), reconcile().json());
        assertEquals(List.of("FAILED", "NOT_CHARGED"), List.of(api.get("/api/payments/" + missing).text("status"),
                api.get("/api/payments/" + missing).text("failureReason")));
        assertEquals(List.of("DECLINED:do_not_honor", "NOT_CHARGED"), outbox("PAYMENT_FAILED").stream()
                .map(row -> payloadOf(row).get("reason").asString()).toList());
    }

    @Test
    @Tag("risk-infra-errors")
    @DisplayName("AC-20: 200 PENDING, 503 и ответ дольше read-timeout — stillPending без изменений, один вызов за прогон")
    void ac20StillPending() {
        String payment = pendingPayment(openInvoice(), "pay-1");
        clock.set(THRESHOLD);
        GatewayStub.Reply[] replies = {
                GatewayStub.Reply.of(200, "{\"chargeId\":\"ch_7\",\"status\":\"PENDING\",\"declineCode\":null}"),
                GatewayStub.Reply.of(503, ""),
                GatewayStub.Reply.of(200, "{\"chargeId\":\"ch_7\",\"status\":\"SUCCEEDED\"}").delayed(Duration.ofSeconds(1))};

        for (int run = 0; run < replies.length; run++) {
            lookupReplies(replies[run]);
            assertEquals(counters(1, 0, 0, 1), reconcile().json());
            assertEquals(run + 1, GATEWAY.requests(GatewayStub.CHARGE_STATUS).size());
        }
        Reply unchanged = api.get("/api/payments/" + payment);
        assertEquals(List.of("PENDING", "3", "null"), List.of(unchanged.text("status"), unchanged.text("attempts"),
                String.valueOf(unchanged.text("chargeId"))));
        assertEquals(0, count("outbox_events"));
    }

    @Test
    @Tag("risk-money")
    @DisplayName("AC-21: возврат PENDING и платёж PENDING другого счёта — 200 SUCCEEDED re_7 зачисляет возврат, checked 2")
    void ac21RefundSucceeded() {
        String payment = pay(openInvoice(), "pay-1").text("id");
        String refund = pendingRefund(payment);
        pendingPayment(openInvoice(), "pay-2");
        clock.set(THRESHOLD);
        lookupReplies(GatewayStub.Reply.of(200, "{\"chargeId\":\"ch_8\",\"status\":\"PENDING\",\"declineCode\":null}"));
        refundLookupReplies(GatewayStub.Reply.of(200, "{\"refundId\":\"re_7\",\"status\":\"SUCCEEDED\"}"));

        assertEquals(counters(2, 1, 0, 1), reconcile().json());

        Reply refunds = api.get("/api/payments/" + payment + "/refunds");
        assertEquals(List.of("SUCCEEDED", "re_7"), List.of(refunds.json().get(0).get("status").asString(),
                refunds.json().get(0).get("gatewayRefundId").asString()));
        assertEquals(List.of("PARTIALLY_REFUNDED", "30.00"), List.of(api.get("/api/payments/" + payment).text("status"),
                api.get("/api/payments/" + payment).text("refundedAmount")));
        assertEquals("30.00", payloadOf(outbox("PAYMENT_REFUNDED").get(0)).get("refundedTotal").asString());
        assertEquals("merchantReference=" + refund, GATEWAY.requests(GatewayStub.REFUND_STATUS).get(0).query());
    }

    @Test
    @DisplayName("AC-21: возврат — 200 FAILED, 404 и 503: FAILED с причиной FAILED, NOT_REFUNDED, без изменений")
    void ac21RefundOtherAnswers() {
        String payment = pay(openInvoice(), "pay-1").text("id");
        List<String[]> variants = List.of(
                new String[] {"200", "{\"refundId\":\"re_8\",\"status\":\"FAILED\"}", "FAILED", "FAILED"},
                new String[] {"404", "", "FAILED", "NOT_REFUNDED"},
                new String[] {"503", "", "PENDING", "null"});

        for (String[] variant : variants) {
            clock.set(T0);
            String refund = pendingRefund(payment);
            clock.set(THRESHOLD);
            refundLookupReplies(GatewayStub.Reply.of(Integer.parseInt(variant[0]), variant[1]));
            reconcile();
            Reply view = api.get("/api/payments/" + payment + "/refunds");
            Reply current = findRefund(view, refund);
            assertEquals(List.of(variant[2], variant[3]), List.of(current.text("status"),
                    String.valueOf(current.text("failureReason"))));
        }
        assertEquals(List.of("SUCCEEDED", "0.00"), List.of(api.get("/api/payments/" + payment).text("status"),
                api.get("/api/payments/" + payment).text("refundedAmount")));
    }

    @Test
    @Tag("risk-order")
    @DisplayName("AC-21: созданные при одних часах платежи и возвраты проверяются в порядке создания, сначала платежи")
    void ac21ChecksInCreationOrder() {
        String first = pendingPayment(openInvoice(), "pay-1");
        String second = pendingPayment(openInvoice(), "pay-2");
        String payment = pay(openInvoice(), "pay-3").text("id");
        String firstRefund = pendingRefund(payment);
        String secondRefund = pendingRefund(payment);
        clock.set(THRESHOLD);

        assertEquals(counters(4, 0, 4, 0), reconcile().json());

        assertEquals(List.of("merchantReference=" + first, "merchantReference=" + second),
                GATEWAY.requests(GatewayStub.CHARGE_STATUS).stream().map(GatewayStub.Recorded::query).toList());
        assertEquals(List.of("merchantReference=" + firstRefund, "merchantReference=" + secondRefund),
                GATEWAY.requests(GatewayStub.REFUND_STATUS).stream().map(GatewayStub.Recorded::query).toList());
        assertTrue(GATEWAY.requests().indexOf(GATEWAY.requests(GatewayStub.CHARGE_STATUS).get(1))
                < GATEWAY.requests().indexOf(GATEWAY.requests(GatewayStub.REFUND_STATUS).get(0)));
    }

    @Test
    @Tag("risk-time")
    @DisplayName("AC-22: при reconcile-interval PT1H фоновых запросов статуса за время теста нет — первый прогон через интервал")
    void ac22NoBackgroundRunBeforeInterval() {
        pendingPayment(openInvoice(), "pay-1");
        clock.set(T0.plus(Duration.ofHours(2)));

        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(2))
                .until(() -> GATEWAY.requests(GatewayStub.CHARGE_STATUS).isEmpty());

        assertTrue(GATEWAY.requests(GatewayStub.CHARGE_STATUS).isEmpty());
    }

    private String pendingRefund(String payment) {
        GATEWAY.always(GatewayStub.REFUND, GatewayStub.Reply.of(503, ""));
        String refund = refund(payment, "ref-" + System.nanoTime(), "30.00").text("id");
        GATEWAY.always(GatewayStub.REFUND, GatewayStub.REFUND_SUCCEEDED);
        return refund;
    }

    private static void lookupReplies(GatewayStub.Reply reply) {
        GATEWAY.always(GatewayStub.CHARGE_STATUS, reply);
    }

    private static void refundLookupReplies(GatewayStub.Reply reply) {
        GATEWAY.always(GatewayStub.REFUND_STATUS, reply);
    }

    private Reply reconcile() {
        Reply reply = api.post("/api/payments/reconcile", "");
        assertEquals(200, reply.status());
        return reply;
    }

    private static Reply findRefund(Reply list, String refundId) {
        for (int index = 0; index < list.json().size(); index++) {
            if (list.json().get(index).get("id").asString().equals(refundId)) {
                return new Reply(200, list.json().get(index), Duration.ZERO);
            }
        }
        throw new AssertionError("refund " + refundId + " is not listed");
    }

    private static tools.jackson.databind.JsonNode counters(int checked, int succeeded, int failed, int stillPending) {
        return JSON.readTree("{\"checked\":" + checked + ",\"succeeded\":" + succeeded + ",\"failed\":" + failed
                + ",\"stillPending\":" + stillPending + "}");
    }
}
