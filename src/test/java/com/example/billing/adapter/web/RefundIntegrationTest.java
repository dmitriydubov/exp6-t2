package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.support.ApiClient.Reply;
import com.example.billing.support.GatewayStub;
import com.example.billing.support.GatewayStub.Recorded;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Partial refunds of a settled payment through HTTP, the database and the gateway stub.
 */
class RefundIntegrationTest extends PaymentIntegrationSupport {

    @Test
    @Tag("risk-money")
    @Tag("risk-atomicity")
    @DisplayName("AC-23: ref-1 на 30.00 и ref-2 на 90.50 — PARTIALLY_REFUNDED, затем REFUNDED; ref-3 на 0.01 — 422")
    void ac23PartialThenFullRefund() {
        String payment = pay(openInvoice(), "pay-1").text("id");

        Reply first = refund(payment, "ref-1", "30.00");

        assertEquals(201, first.status());
        String refund = first.text("id");
        assertEquals(JSON.readTree("{\"id\":\"" + refund + "\",\"paymentId\":\"" + payment + "\",\"amount\":\"30.00\","
                + "\"status\":\"SUCCEEDED\",\"gatewayRefundId\":\"re_1\",\"failureReason\":null,"
                + "\"createdAt\":\"2027-03-10T12:00:00Z\",\"updatedAt\":\"2027-03-10T12:00:00Z\",\"replayed\":false}"),
                first.json());
        Recorded call = GATEWAY.requests(GatewayStub.REFUND).get(0);
        assertEquals(refund, call.header("Idempotency-Key"));
        assertEquals(JSON.readTree("{\"chargeId\":\"ch_1\",\"merchantReference\":\"" + refund
                + "\",\"amount\":\"30.00\"}"), JSON.readTree(call.body()));
        assertEquals(List.of("30.00", "PARTIALLY_REFUNDED"), List.of(api.get("/api/payments/" + payment)
                .text("refundedAmount"), api.get("/api/payments/" + payment).text("status")));
        assertEquals(JSON.readTree("{\"paymentId\":\"" + payment + "\",\"refundId\":\"" + refund
                + "\",\"amount\":\"30.00\",\"refundedTotal\":\"30.00\"}"), payloadOf(outbox("PAYMENT_REFUNDED").get(0)));
        assertEquals(List.of("PAYMENT", payment), List.of(outbox("PAYMENT_REFUNDED").get(0).get("aggregate_type"),
                outbox("PAYMENT_REFUNDED").get(0).get("aggregate_id")));
        assertEquals(List.of("PAYMENT_SUCCEEDED", "PAYMENT_REFUNDED"), auditTypes("PAYMENT", payment));

        assertEquals("SUCCEEDED", refund(payment, "ref-2", "90.50").text("status"));

        assertEquals(List.of("120.50", "REFUNDED"), List.of(api.get("/api/payments/" + payment).text("refundedAmount"),
                api.get("/api/payments/" + payment).text("status")));
        assertEquals("120.50", payloadOf(outbox("PAYMENT_REFUNDED").get(1)).get("refundedTotal").asString());
        Reply third = refund(payment, "ref-3", "0.01");
        assertEquals("422 PAYMENT_NOT_REFUNDABLE REFUNDED", third.status() + " " + third.error());
        String invoice = api.get("/api/payments/" + payment).text("invoiceId");
        assertEquals("PAID", api.get("/api/invoices/" + invoice).text("status"));
    }

    @Test
    @Tag("risk-infra-errors")
    @DisplayName("AC-24: FAILED от шлюза, отказ 409, 503 затем успех и всегда 503 — коды 201, 201, 201, 202")
    void ac24GatewayOutcomes() {
        String payment = pay(openInvoice(), "pay-1").text("id");
        GATEWAY.script(GatewayStub.REFUND, GatewayStub.Reply.of(201, "{\"refundId\":\"re_2\",\"status\":\"FAILED\"}"),
                GatewayStub.Reply.of(409, ""), GatewayStub.Reply.of(503, ""));

        Reply failed = refund(payment, "ref-1", "30.00");
        Reply rejected = refund(payment, "ref-2", "30.00");
        Reply retried = refund(payment, "ref-3", "30.00");
        GATEWAY.always(GatewayStub.REFUND, GatewayStub.Reply.of(503, ""));
        Reply pending = refund(payment, "ref-4", "30.00");

        assertEquals(List.of(201, "FAILED", "FAILED", "re_2"), List.of(failed.status(), failed.text("status"),
                failed.text("failureReason"), failed.text("gatewayRefundId")));
        assertEquals(List.of(201, "FAILED", "GATEWAY_REJECTED:409"), List.of(rejected.status(), rejected.text("status"),
                rejected.text("failureReason")));
        assertEquals(List.of(201, "SUCCEEDED"), List.of(retried.status(), retried.text("status")));
        List<Recorded> retriedCalls = GATEWAY.requests(GatewayStub.REFUND).stream()
                .filter(call -> retried.text("id").equals(call.header("Idempotency-Key"))).toList();
        assertEquals(2, retriedCalls.size());
        assertEquals(retriedCalls.get(0).body(), retriedCalls.get(1).body());
        assertEquals(List.of(202, "PENDING"), List.of(pending.status(), pending.text("status")));
        assertEquals(3, GATEWAY.requests(GatewayStub.REFUND).stream()
                .filter(call -> pending.text("id").equals(call.header("Idempotency-Key"))).count());
        assertEquals("30.00", api.get("/api/payments/" + payment).text("refundedAmount"));
        assertEquals(1, outbox("PAYMENT_REFUNDED").size());
    }

    @Test
    @Tag("risk-replay")
    @DisplayName("AC-25: повтор ref-1 с 30.00 и 30 — 200 replayed; 31.00 — 409 IDEMPOTENCY_CONFLICT; повтор после REFUNDED — 200")
    void ac25Replay() {
        String payment = pay(openInvoice(), "pay-1").text("id");
        String refund = refund(payment, "ref-1", "30.00").text("id");

        Reply same = refund(payment, "ref-1", "30.00");
        Reply shorter = refund(payment, "ref-1", "30");
        Reply conflict = refund(payment, "ref-1", "31.00");
        refund(payment, "ref-2", "90.50");
        Reply afterFull = refund(payment, "ref-1", "30.00");

        for (Reply replay : List.of(same, shorter, afterFull)) {
            assertEquals(List.of(200, refund, "true"), List.of(replay.status(), replay.text("id"),
                    replay.text("replayed")));
        }
        assertEquals("409 IDEMPOTENCY_CONFLICT ref-1", conflict.status() + " " + conflict.error());
        assertEquals(2, GATEWAY.requests(GatewayStub.REFUND).size());
    }

    @Test
    @Tag("risk-input-cost")
    @Tag("risk-storage")
    @Tag("risk-money")
    @DisplayName("AC-26: 400 amount быстро, 404, 422 PAYMENT_NOT_REFUNDABLE и REFUND_EXCEEDS_PAYMENT с остатком 40.50")
    void ac26Refusals() {
        String payment = pay(openInvoice(), "pay-1").text("id");
        String pendingPayment = pendingPayment(openInvoice(), "pay-2");
        refund(payment, "ref-1", "30.00");
        GATEWAY.always(GatewayStub.REFUND, GatewayStub.Reply.of(503, ""));
        refund(payment, "ref-2", "50.00");
        GATEWAY.always(GatewayStub.REFUND, GatewayStub.REFUND_SUCCEEDED);
        int calls = GATEWAY.requests(GatewayStub.REFUND).size();
        long rows = count("refunds");

        Reply huge = refund(payment, "ref-3", "1E+20000000");
        assertEquals("400 VALIDATION amount", huge.status() + " " + huge.error());
        assertTrue(huge.elapsed().compareTo(Duration.ofSeconds(1)) < 0);
        assertEquals("400 VALIDATION amount", error(refund(payment, "ref-3", "1000000000000.00")));
        assertEquals("400 VALIDATION paymentId", error(refund("bad%20id", "ref-3", "1.00")));
        assertEquals("404 NOT_FOUND unknown-1", error(refund("unknown-1", "ref-3", "1.00")));
        assertEquals("422 PAYMENT_NOT_REFUNDABLE PENDING", error(refund(pendingPayment, "ref-3", "1.00")));
        assertEquals("422 REFUND_EXCEEDS_PAYMENT 40.50", error(refund(payment, "ref-3", "40.51")));
        assertEquals(calls, GATEWAY.requests(GatewayStub.REFUND).size());
        assertEquals(rows, count("refunds"));
        assertEquals(201, refund(payment, "ref-3", "40.50").status());
    }

    @Test
    @Tag("risk-order")
    @DisplayName("AC-27: возвраты платежа в порядке создания при одних часах; без возвратов — []; неизвестный платёж — 404")
    void ac27ListRefunds() {
        String payment = pay(openInvoice(), "pay-1").text("id");
        String empty = pay(openInvoice(), "pay-1").text("id");
        Reply first = refund(payment, "ref-1", "30.00");
        Reply second = refund(payment, "ref-2", "10.00");

        Reply list = api.get("/api/payments/" + payment + "/refunds");

        assertEquals(200, list.status());
        assertEquals(List.of(first.json(), second.json()), List.of(list.json().get(0), list.json().get(1)));
        assertEquals(2, list.json().size());
        assertEquals(0, api.get("/api/payments/" + empty + "/refunds").json().size());
        assertEquals("404 NOT_FOUND unknown-1", error(api.get("/api/payments/unknown-1/refunds")));
    }

    @Test
    @Tag("risk-race")
    @Tag("risk-money")
    @Tag("risk-replay")
    @DisplayName("AC-28: 10 параллельных возвратов по 20.00 — ровно 6 по 201 и 4 по 422; одинаковые ref-x — один возврат")
    void ac28ParallelRefunds() throws Exception {
        String payment = pay(openInvoice(), "pay-1").text("id");
        GATEWAY.always(GatewayStub.REFUND, GatewayStub.REFUND_SUCCEEDED.delayed(Duration.ofMillis(100)));
        AtomicBoolean watching = new AtomicBoolean(true);
        AtomicReference<BigDecimal> maxReserved = new AtomicReference<>(BigDecimal.ZERO);
        Thread watcher = new Thread(() -> watchReserved(payment, watching, maxReserved));
        watcher.start();
        List<Callable<Reply>> different = new ArrayList<>();
        for (int index = 0; index < 10; index++) {
            String key = "ref-" + index;
            different.add(() -> refund(payment, key, "20.00"));
        }

        List<Reply> replies = together(different);
        watching.set(false);
        watcher.join();

        assertEquals(6, replies.stream().filter(reply -> reply.status() == 201).count());
        assertEquals(4, replies.stream().filter(reply -> reply.status() == 422
                && "REFUND_EXCEEDS_PAYMENT".equals(reply.text("error"))).count());
        Reply settled = api.get("/api/payments/" + payment);
        assertEquals(List.of("120.00", "PARTIALLY_REFUNDED"), List.of(settled.text("refundedAmount"),
                settled.text("status")));
        assertEquals(0, new BigDecimal("120.00").compareTo(reserved(payment)));
        assertTrue(maxReserved.get().compareTo(new BigDecimal("120.50")) <= 0, maxReserved::toString);

        String second = pay(openInvoice(), "pay-2").text("id");
        int calls = GATEWAY.requests(GatewayStub.REFUND).size();
        List<Callable<Reply>> same = new ArrayList<>();
        for (int index = 0; index < 10; index++) {
            same.add(() -> refund(second, "ref-x", "20.00"));
        }
        List<Reply> sameReplies = together(same);

        assertEquals(1, sameReplies.stream().filter(reply -> reply.status() == 201).count());
        assertTrue(sameReplies.stream().filter(reply -> reply.status() != 201)
                .allMatch(reply -> reply.status() == 200 && "true".equals(reply.text("replayed"))));
        assertEquals(calls + 1, GATEWAY.requests(GatewayStub.REFUND).size());
        assertEquals(1, api.get("/api/payments/" + second + "/refunds").json().size());
    }

    private void watchReserved(String payment, AtomicBoolean watching, AtomicReference<BigDecimal> max) {
        while (watching.get()) {
            BigDecimal reserved = reserved(payment);
            max.accumulateAndGet(reserved, BigDecimal::max);
        }
    }

    private BigDecimal reserved(String payment) {
        return jdbc.sql("SELECT COALESCE(SUM(amount), 0) FROM refunds WHERE payment_id = :id "
                + "AND status IN ('SUCCEEDED', 'PENDING')").param("id", payment).query(BigDecimal.class).single();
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

    private static String error(Reply reply) {
        return reply.status() + " " + reply.error();
    }
}
