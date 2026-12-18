package com.example.billing.adapter.web;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.support.ApiClient.Reply;
import com.example.billing.support.GatewayStub;
import com.example.billing.support.PaymentScenario.InvoiceRef;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Parallel payments, manual operations and a held invoice row lock against the running service.
 */
@TestPropertySource(properties = "billing.gateway.read-timeout=PT5S")
class PaymentConcurrencyIntegrationTest extends PaymentIntegrationSupport {

    private static final int THREADS = 10;

    @Autowired
    TransactionTemplate transactions;

    @Test
    @Tag("risk-race")
    @Tag("risk-replay")
    @DisplayName("AC-9: пока вызов шлюза висит, транзакция не держит счёт: список, pay, pay-2 и повтор pay-1 отвечают сразу")
    void ac9GatewayCallHoldsNoTransaction() throws Exception {
        InvoiceRef invoice = openInvoice();
        CountDownLatch release = new CountDownLatch(1);
        GATEWAY.script(GatewayStub.CHARGE, GatewayStub.CHARGE_SUCCEEDED.heldUntil(release));
        CompletableFuture<Reply> first = CompletableFuture.supplyAsync(() -> pay(invoice, "pay-1"));
        await().atMost(Duration.ofSeconds(5)).until(() -> GATEWAY.requests(GatewayStub.CHARGE).size() == 1);

        Reply list = api.get(invoice.paymentsPath());
        Reply manual = api.post("/api/invoices/" + invoice.id() + "/pay", "");
        Reply other = pay(invoice, "pay-2");
        Reply replay = pay(invoice, "pay-1");
        boolean stillWaiting = !first.isDone();
        release.countDown();
        Reply finished = first.get(10, TimeUnit.SECONDS);

        assertTrue(stillWaiting);
        String id = list.json().get(0).get("id").asString();
        assertEquals(List.of(1, "PENDING", "0", "null"), List.of(list.json().size(),
                list.json().get(0).get("status").asString(), list.json().get(0).get("attempts").asString(),
                list.json().get(0).get("chargeId").toString()));
        assertEquals("409 PAYMENT_IN_PROGRESS " + id, manual.status() + " " + manual.error());
        assertEquals("409 PAYMENT_IN_PROGRESS " + id, other.status() + " " + other.error());
        assertEquals(List.of(200, "PENDING", "true"), List.of(replay.status(), replay.text("status"),
                replay.text("replayed")));
        assertEquals(1, GATEWAY.requests(GatewayStub.CHARGE).size());
        assertEquals(List.of(201, "SUCCEEDED", id), List.of(finished.status(), finished.text("status"),
                finished.text("id")));
    }

    @Test
    @Tag("risk-race")
    @Tag("risk-replay")
    @DisplayName("AC-29: 10 параллельных платежей с разными ключами — один платёж и один вызов, остальные 409 или 422")
    void ac29ParallelPaymentsWithDifferentKeys() throws Exception {
        InvoiceRef invoice = openInvoice();
        GATEWAY.always(GatewayStub.CHARGE, GatewayStub.CHARGE_SUCCEEDED.delayed(Duration.ofMillis(200)));
        List<Callable<Reply>> calls = new ArrayList<>();
        for (int index = 0; index < THREADS; index++) {
            String key = "pay-" + index;
            calls.add(() -> pay(invoice, key));
        }

        List<Integer> statuses = statuses(runTogether(calls));

        assertEquals(1, statuses.stream().filter(status -> status == 201).count());
        assertTrue(statuses.stream().allMatch(status -> status == 201 || status == 409 || status == 422), statuses::toString);
        assertEquals(1, count("payments"));
        assertEquals(1, GATEWAY.requests(GatewayStub.CHARGE).size());
        assertEquals(1, outbox("INVOICE_PAID").size());
    }

    @Test
    @Tag("risk-race")
    @Tag("risk-replay")
    @DisplayName("AC-29: 10 параллельных одинаковых pay-1 — один платёж и один вызов, остальные 200 replayed")
    void ac29ParallelSameKey() throws Exception {
        InvoiceRef invoice = openInvoice();
        GATEWAY.always(GatewayStub.CHARGE, GatewayStub.CHARGE_SUCCEEDED.delayed(Duration.ofMillis(200)));
        List<Callable<Reply>> calls = new ArrayList<>();
        for (int index = 0; index < THREADS; index++) {
            calls.add(() -> pay(invoice, "pay-1"));
        }

        List<Reply> replies = runTogether(calls);

        assertEquals(1, replies.stream().filter(reply -> reply.status() == 201).count());
        assertTrue(replies.stream().filter(reply -> reply.status() != 201)
                .allMatch(reply -> reply.status() == 200 && "true".equals(reply.text("replayed"))));
        assertEquals(1, count("payments"));
        assertEquals(1, GATEWAY.requests(GatewayStub.CHARGE).size());
    }

    @Test
    @Tag("risk-race")
    @Tag("risk-state")
    @DisplayName("AC-29: платёж одновременно с ручными pay и void, 20 повторов — выигрывает ровно одна операция")
    void ac29PaymentRacesManualOperations() throws Exception {
        GATEWAY.always(GatewayStub.CHARGE, GatewayStub.CHARGE_SUCCEEDED.delayed(Duration.ofMillis(200)));
        for (String manual : List.of("pay", "void")) {
            for (int round = 0; round < 20; round++) {
                InvoiceRef invoice = openInvoice();
                int callsBefore = GATEWAY.requests(GatewayStub.CHARGE).size();
                List<Reply> replies = runTogether(List.of(() -> pay(invoice, "pay-1"),
                        () -> api.post("/api/invoices/" + invoice.id() + "/" + manual, "")));
                Reply payment = replies.get(0);
                Reply operation = replies.get(1);
                if (payment.status() == 201) {
                    assertTrue(operation.status() == 409 || operation.status() == 422, operation::error);
                } else {
                    assertEquals(List.of(200, 422, "INVOICE_NOT_OPEN"),
                            List.of(operation.status(), payment.status(), payment.text("error")));
                    assertEquals(callsBefore, GATEWAY.requests(GatewayStub.CHARGE).size());
                }
                assertTrue(outbox("INVOICE_PAID").stream()
                        .filter(row -> invoice.id().equals(row.get("aggregate_id"))).count() <= 1);
            }
        }
    }

    @Test
    @Tag("risk-infra-errors")
    @Tag("risk-race")
    @DisplayName("AC-42: строка счёта держится FOR UPDATE дольше таймаута блокировки — /payments 409 примерно через 2 с")
    void ac42LockTimeoutIsConflict() {
        InvoiceRef invoice = openInvoice();

        Reply conflict = transactions.execute(status -> {
            jdbc.sql("SELECT id FROM invoices WHERE id = :id FOR UPDATE").param("id", invoice.id())
                    .query(String.class).single();
            return pay(invoice, "pay-1");
        });

        assertEquals("409 CONCURRENT_MODIFICATION transaction", conflict.status() + " " + conflict.error());
        assertTrue(conflict.elapsed().compareTo(Duration.ofMillis(1500)) > 0, conflict.elapsed()::toString);
        assertTrue(conflict.elapsed().compareTo(Duration.ofSeconds(5)) < 0, conflict.elapsed()::toString);
        assertEquals(0, count("payments"));
        assertFalse(GATEWAY.requests().stream().anyMatch(request -> request.route().equals(GatewayStub.CHARGE)));
    }

    private static List<Reply> runTogether(List<Callable<Reply>> calls) throws Exception {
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

    private static List<Integer> statuses(List<Reply> replies) {
        return replies.stream().map(Reply::status).toList();
    }
}
