package com.example.billing.adapter.web;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.support.ApiClient.Reply;
import com.example.billing.support.GatewayStub;
import com.example.billing.support.GatewayStub.Recorded;
import com.example.billing.support.PaymentScenario.InvoiceRef;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Payments of an invoice through the HTTP API, the database and the gateway stub.
 */
class PaymentApiIntegrationTest extends PaymentIntegrationSupport {

    @Test
    @Tag("risk-atomicity")
    @Tag("risk-storage")
    @DisplayName("AC-1: /payments при ответе 201 SUCCEEDED — 201, счёт PAID, одна строка INVOICE_PAID в outbox, аудит")
    void ac1PaymentSucceeds() {
        InvoiceRef invoice = openInvoice();

        Reply created = pay(invoice, "pay-1");

        assertEquals(201, created.status());
        String id = created.text("id");
        assertEquals(JSON.readTree("{\"id\":\"" + id + "\",\"invoiceId\":\"" + invoice.id() + "\",\"accountId\":\""
                + invoice.accountId() + "\",\"amount\":\"120.50\",\"refundedAmount\":\"0.00\",\"status\":\"SUCCEEDED\","
                + "\"chargeId\":\"ch_1\",\"failureReason\":null,\"attempts\":1,\"createdAt\":\"2027-03-10T12:00:00Z\","
                + "\"updatedAt\":\"2027-03-10T12:00:00Z\",\"replayed\":false}"), created.json());
        List<Recorded> charges = GATEWAY.requests(GatewayStub.CHARGE);
        assertEquals(1, charges.size());
        assertEquals("application/json", charges.get(0).header("Content-Type"));
        assertEquals(id, charges.get(0).header("Idempotency-Key"));
        assertEquals(JSON.readTree("{\"merchantReference\":\"" + id + "\",\"amount\":\"120.50\",\"currency\":\"USD\","
                + "\"description\":\"Invoice " + invoice.id() + "\"}"), JSON.readTree(charges.get(0).body()));
        Reply paidInvoice = api.get("/api/invoices/" + invoice.id());
        assertEquals(List.of("PAID", "2027-03-10T12:00:00Z"),
                List.of(paidInvoice.text("status"), paidInvoice.text("paidAt")));
        List<Map<String, Object>> outbox = outbox();
        assertEquals(1, outbox.size());
        assertEquals(List.of("INVOICE", invoice.id(), "INVOICE_PAID"), List.of(outbox.get(0).get("aggregate_type"),
                outbox.get(0).get("aggregate_id"), outbox.get(0).get("event_type")));
        assertEquals(JSON.readTree("{\"invoiceId\":\"" + invoice.id() + "\",\"accountId\":\"" + invoice.accountId()
                + "\",\"subscriptionId\":\"" + invoice.subscriptionId() + "\",\"paymentId\":\"" + id
                + "\",\"amount\":\"120.50\",\"paidAt\":\"2027-03-10T12:00:00Z\"}"), payloadOf(outbox.get(0)));
        assertEquals(T0, ((OffsetDateTime) outbox.get(0).get("created_at")).toInstant());
        assertEquals(List.of("PAYMENT_SUCCEEDED"), auditTypes("PAYMENT", id));
        assertEquals(List.of("INVOICE_ISSUED", "INVOICE_PAID"), auditTypes("INVOICE", invoice.id()));
    }

    @Test
    @DisplayName("AC-3: заглушка 201 PENDING — 202, платёж PENDING с ch_2, счёт OPEN, outbox и аудит без новых строк")
    void ac3PendingCharge() {
        InvoiceRef invoice = openInvoice();
        GATEWAY.always(GatewayStub.CHARGE,
                GatewayStub.Reply.of(201, "{\"chargeId\":\"ch_2\",\"status\":\"PENDING\",\"declineCode\":null}"));

        Reply accepted = pay(invoice, "pay-1");

        assertEquals(202, accepted.status());
        assertEquals(List.of("PENDING", "ch_2", "1"), List.of(accepted.text("status"), accepted.text("chargeId"),
                accepted.text("attempts")));
        assertNull(accepted.text("failureReason"));
        assertEquals("OPEN", api.get("/api/invoices/" + invoice.id()).text("status"));
        assertEquals(0, count("outbox_events"));
        assertEquals(List.of(), auditTypes("PAYMENT", accepted.text("id")));
        assertEquals(List.of("INVOICE_ISSUED"), auditTypes("INVOICE", invoice.id()));
    }

    @Test
    @Tag("risk-state")
    @DisplayName("AC-4: DECLINED — 201 FAILED, счёт OPEN, outbox PAYMENT_FAILED; затем pay-2 — 201 SUCCEEDED")
    void ac4DeclinedThenNewAttempt() {
        InvoiceRef invoice = openInvoice();
        GATEWAY.script(GatewayStub.CHARGE, GatewayStub.Reply.of(201,
                "{\"chargeId\":\"ch_3\",\"status\":\"DECLINED\",\"declineCode\":\"insufficient_funds\"}"));

        Reply declined = pay(invoice, "pay-1");

        assertEquals(201, declined.status());
        assertEquals(List.of("FAILED", "DECLINED:insufficient_funds", "ch_3", "1"), List.of(declined.text("status"),
                declined.text("failureReason"), declined.text("chargeId"), declined.text("attempts")));
        Reply open = api.get("/api/invoices/" + invoice.id());
        assertEquals("OPEN", open.text("status"));
        assertNull(open.text("paidAt"));
        Map<String, Object> failed = outbox().get(0);
        assertEquals(List.of("PAYMENT", declined.text("id"), "PAYMENT_FAILED"),
                List.of(failed.get("aggregate_type"), failed.get("aggregate_id"), failed.get("event_type")));
        assertEquals(JSON.readTree("{\"paymentId\":\"" + declined.text("id") + "\",\"invoiceId\":\"" + invoice.id()
                + "\",\"reason\":\"DECLINED:insufficient_funds\"}"), payloadOf(failed));

        Reply second = pay(invoice, "pay-2");

        assertEquals(201, second.status());
        assertEquals("SUCCEEDED", second.text("status"));
        assertEquals("PAID", api.get("/api/invoices/" + invoice.id()).text("status"));
    }

    @Test
    @Tag("risk-infra-errors")
    @DisplayName("AC-5: шлюз отвечает 422 — один вызов, 201 FAILED GATEWAY_REJECTED:422, outbox PAYMENT_FAILED, счёт OPEN")
    void ac5GatewayRejects() {
        InvoiceRef invoice = openInvoice();
        GATEWAY.always(GatewayStub.CHARGE, GatewayStub.Reply.of(422, "{\"error\":\"invalid\"}"));

        Reply rejected = pay(invoice, "pay-1");

        assertEquals(201, rejected.status());
        assertEquals(List.of("FAILED", "GATEWAY_REJECTED:422", "1"), List.of(rejected.text("status"),
                rejected.text("failureReason"), rejected.text("attempts")));
        assertEquals(1, GATEWAY.requests(GatewayStub.CHARGE).size());
        assertEquals("GATEWAY_REJECTED:422", payloadOf(outbox("PAYMENT_FAILED").get(0)).get("reason").asString());
        assertEquals("OPEN", api.get("/api/invoices/" + invoice.id()).text("status"));
    }

    @Test
    @Tag("risk-replay")
    @DisplayName("AC-10: повтор pay-1 и \" pay-1 \" после SUCCEEDED и FAILED — 200 replayed без вызовов и новых строк")
    void ac10Replay() {
        InvoiceRef paid = openInvoice();
        Reply succeeded = pay(paid, "pay-1");
        InvoiceRef declined = openInvoice();
        GATEWAY.script(GatewayStub.CHARGE, GatewayStub.Reply.of(201,
                "{\"chargeId\":\"ch_3\",\"status\":\"DECLINED\",\"declineCode\":null}"));
        Reply failed = pay(declined, "pay-1");
        long outboxRows = count("outbox_events");
        long auditRows = count("audit_events");

        Reply replayPaid = pay(paid, " pay-1 ");
        Reply replayFailed = pay(declined, "pay-1");

        assertEquals(List.of(200, 200), List.of(replayPaid.status(), replayFailed.status()));
        assertEquals(List.of(succeeded.text("id"), "SUCCEEDED", "true"), List.of(replayPaid.text("id"),
                replayPaid.text("status"), replayPaid.text("replayed")));
        assertEquals(List.of(failed.text("id"), "FAILED", "DECLINED:", "true"), List.of(replayFailed.text("id"),
                replayFailed.text("status"), replayFailed.text("failureReason"), replayFailed.text("replayed")));
        assertEquals(2, GATEWAY.requests(GatewayStub.CHARGE).size());
        assertEquals(outboxRows, count("outbox_events"));
        assertEquals(auditRows, count("audit_events"));
        assertEquals(2, count("payments"));
    }

    @Test
    @Tag("risk-storage")
    @Tag("risk-state")
    @DisplayName("AC-11: 400 invoiceId и body, ключ из 64 символов, 404, 422 INVOICE_NOT_OPEN, 409 PAYMENT_IN_PROGRESS")
    void ac11Refusals() {
        InvoiceRef invoice = openInvoice();
        InvoiceRef busy = openInvoice();
        String pending = pendingPayment(busy, "pay-1");
        int callsBefore = GATEWAY.requests(GatewayStub.CHARGE).size();

        assertEquals("400 VALIDATION invoiceId", statusAndError(api.post("/api/invoices/bad%20id/payments", "{}")));
        assertEquals("400 VALIDATION body", statusAndError(api.post(invoice.paymentsPath(), "{broken")));
        assertEquals("400 VALIDATION idempotencyKey",
                statusAndError(api.post(invoice.paymentsPath(), "{\"idempotencyKey\":\"" + "k".repeat(65) + "\"}")));
        assertEquals("404 NOT_FOUND unknown-1", statusAndError(api.post("/api/invoices/unknown-1/payments",
                "{\"idempotencyKey\":\"pay-1\"}")));
        assertEquals("409 PAYMENT_IN_PROGRESS " + pending, statusAndError(pay(busy, "pay-2")));
        assertEquals(callsBefore, GATEWAY.requests(GatewayStub.CHARGE).size());
        assertEquals(1, count("payments"));

        assertEquals(201, pay(invoice, "k".repeat(64)).status());
        assertEquals("422 INVOICE_NOT_OPEN PAID", statusAndError(pay(invoice, "pay-3")));
    }

    @Test
    @Tag("risk-order")
    @DisplayName("AC-12: чтение платежа и списка счёта в порядке создания при одних часах; пустой список; 404 и 400")
    void ac12ReadPayments() {
        InvoiceRef invoice = openInvoice();
        GATEWAY.script(GatewayStub.CHARGE, GatewayStub.Reply.of(201,
                "{\"chargeId\":\"ch_3\",\"status\":\"DECLINED\",\"declineCode\":\"x\"}"));
        Reply first = pay(invoice, "pay-1");
        Reply second = pay(invoice, "pay-2");
        InvoiceRef empty = openInvoice();

        Reply one = api.get("/api/payments/" + first.text("id"));
        Reply list = api.get(invoice.paymentsPath());

        assertEquals(200, one.status());
        assertEquals(withReplayed(first.json(), false), one.json());
        assertEquals(List.of(withReplayed(first.json(), false), withReplayed(second.json(), false)),
                List.of(list.json().get(0), list.json().get(1)));
        assertEquals(2, list.json().size());
        assertEquals(0, api.get(empty.paymentsPath()).json().size());
        assertEquals("404 NOT_FOUND unknown-1", statusAndError(api.get("/api/payments/unknown-1")));
        assertEquals("404 NOT_FOUND unknown-2", statusAndError(api.get("/api/invoices/unknown-2/payments")));
        assertEquals("400 VALIDATION paymentId", statusAndError(api.get("/api/payments/bad%20id")));
        assertEquals("400 VALIDATION invoiceId", statusAndError(api.get("/api/invoices/bad%20id/payments")));
    }

    @Test
    @Tag("risk-contract")
    @Tag("risk-state")
    @DisplayName("AC-13: pay и void при платеже PENDING — 409; без PENDING — как раньше, ручная оплата не пишет outbox")
    void ac13ManualOperations() {
        InvoiceRef busy = openInvoice();
        String pending = pendingPayment(busy, "pay-1");
        InvoiceRef clean = openInvoice();
        InvoiceRef afterFailure = openInvoice();
        GATEWAY.script(GatewayStub.CHARGE, GatewayStub.Reply.of(422, ""));
        pay(afterFailure, "pay-1");
        long outboxRows = count("outbox_events");

        assertEquals("409 PAYMENT_IN_PROGRESS " + pending,
                statusAndError(api.post("/api/invoices/" + busy.id() + "/pay", "")));
        assertEquals("409 PAYMENT_IN_PROGRESS " + pending,
                statusAndError(api.post("/api/invoices/" + busy.id() + "/void", "")));
        assertEquals("OPEN", api.get("/api/invoices/" + busy.id()).text("status"));
        Reply paid = api.post("/api/invoices/" + clean.id() + "/pay", "");
        assertEquals(List.of(200, "PAID", "2027-03-10T12:00:00Z"), List.of(paid.status(), paid.text("status"),
                paid.text("paidAt")));
        assertEquals("422 INVOICE_NOT_OPEN PAID", statusAndError(api.post("/api/invoices/" + clean.id() + "/pay", "")));
        Reply voided = api.post("/api/invoices/" + afterFailure.id() + "/void", "");
        assertEquals(List.of(200, "VOID"), List.of(voided.status(), voided.text("status")));
        assertEquals(outboxRows, count("outbox_events"));
    }

    @Test
    @Tag("risk-time")
    @Tag("risk-order")
    @DisplayName("AC-30: фоновая публикация ставит published_at строки INVOICE_PAID по часам сервиса не позже чем через 5 с")
    void ac30OutboxPublishedInBackground() {
        pay(openInvoice(), "pay-1");

        await().atMost(Duration.ofSeconds(5)).until(() -> outbox().get(0).get("published_at") != null);

        assertEquals(T0, ((OffsetDateTime) outbox().get(0).get("published_at")).toInstant());
    }

    @Test
    @Tag("risk-storage")
    @Tag("risk-order")
    @DisplayName("AC-31: outbox_events — колонки и типы ТЗ, seq растёт, payload ровно с полями события")
    void ac31OutboxContract() {
        InvoiceRef paid = openInvoice();
        Reply payment = pay(paid, "pay-1");
        InvoiceRef declined = openInvoice();
        GATEWAY.script(GatewayStub.CHARGE, GatewayStub.Reply.of(201,
                "{\"chargeId\":\"ch_3\",\"status\":\"DECLINED\",\"declineCode\":\"insufficient_funds\"}"));
        pay(declined, "pay-1");
        refund(payment.text("id"), "ref-1", "30.00");

        List<Map<String, Object>> columns = jdbc.sql("SELECT column_name, data_type, character_maximum_length, "
                + "is_nullable FROM information_schema.columns WHERE table_name = 'outbox_events' "
                + "ORDER BY ordinal_position").query().listOfRows();
        assertEquals(List.of(
                List.of("id", "character varying", 64L, "NO"),
                List.of("seq", "bigint", "NO"),
                List.of("aggregate_type", "character varying", 64L, "NO"),
                List.of("aggregate_id", "character varying", 64L, "NO"),
                List.of("event_type", "character varying", 64L, "NO"),
                List.of("payload", "character varying", 4000L, "NO"),
                List.of("created_at", "timestamp with time zone", "NO"),
                List.of("published_at", "timestamp with time zone", "YES")),
                columns.stream().map(PaymentApiIntegrationTest::columnShape).toList());
        List<Map<String, Object>> rows = outbox();
        assertEquals(List.of("INVOICE_PAID", "PAYMENT_FAILED", "PAYMENT_REFUNDED"),
                rows.stream().map(row -> row.get("event_type")).toList());
        assertTrue((Long) rows.get(0).get("seq") < (Long) rows.get(1).get("seq"));
        assertTrue((Long) rows.get(1).get("seq") < (Long) rows.get(2).get("seq"));
        assertEquals(List.of("invoiceId", "accountId", "subscriptionId", "paymentId", "amount", "paidAt"),
                fieldNames(payloadOf(rows.get(0))));
        assertEquals("2027-03-10T12:00:00Z", payloadOf(rows.get(0)).get("paidAt").asString());
        assertEquals(List.of("paymentId", "invoiceId", "reason"), fieldNames(payloadOf(rows.get(1))));
        assertEquals(List.of("paymentId", "refundId", "amount", "refundedTotal"), fieldNames(payloadOf(rows.get(2))));
        assertEquals(List.of("30.00", "30.00"), List.of(payloadOf(rows.get(2)).get("amount").asString(),
                payloadOf(rows.get(2)).get("refundedTotal").asString()));
    }

    @Test
    @Tag("risk-contract")
    @DisplayName("AC-34: прежние эндпоинты счетов без платежей — прежние поля, коды и порядок проверок")
    void ac34ExistingInvoiceContract() {
        InvoiceRef invoice = openInvoice();

        Reply read = api.get("/api/invoices/" + invoice.id());
        assertEquals(List.of("id", "subscriptionId", "accountId", "kind", "periodStart", "periodEnd", "lines",
                "subtotal", "total", "status", "issuedAt", "paidAt"), fieldNames(read.json()));
        assertEquals(List.of("RECURRING", "120.50", "OPEN"),
                List.of(read.text("kind"), read.text("total"), read.text("status")));
        assertEquals("400 VALIDATION invoiceId", statusAndError(api.post("/api/invoices/bad%20id/pay", "")));
        assertEquals("404 NOT_FOUND unknown-1", statusAndError(api.post("/api/invoices/unknown-1/void", "")));
        Reply voided = api.post("/api/invoices/" + invoice.id() + "/void", "");
        assertEquals(fieldNames(read.json()), fieldNames(voided.json()));
        assertEquals("VOID", voided.text("status"));
        assertEquals("422 INVOICE_NOT_OPEN VOID", statusAndError(api.post("/api/invoices/" + invoice.id() + "/pay", "")));
        assertFalse(GATEWAY.requests().stream().anyMatch(request -> request.route().startsWith("POST")));
    }

    private static List<Object> columnShape(Map<String, Object> column) {
        Object length = column.get("character_maximum_length");
        return length == null
                ? List.of(column.get("column_name"), column.get("data_type"), column.get("is_nullable"))
                : List.of(column.get("column_name"), column.get("data_type"), ((Number) length).longValue(),
                        column.get("is_nullable"));
    }

    private static List<String> fieldNames(JsonNode node) {
        return node.propertyNames().stream().toList();
    }

    private static JsonNode withReplayed(JsonNode view, boolean replayed) {
        return JSON.readTree(view.toString().replace("\"replayed\":" + !replayed, "\"replayed\":" + replayed));
    }

    private static String statusAndError(Reply reply) {
        return reply.status() + " " + reply.error();
    }
}
