package com.example.billing.adapter.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.example.billing.application.ChargeOrder;
import com.example.billing.application.ChargeReply;
import com.example.billing.application.GatewayChargeStatus;
import com.example.billing.application.GatewayRefundStatus;
import com.example.billing.application.GatewayReply;
import com.example.billing.application.RefundOrder;
import com.example.billing.application.RefundReply;
import com.example.billing.domain.Money;
import com.example.billing.support.GatewayStub;
import com.example.billing.support.GatewayStub.Recorded;
import com.example.billing.support.GatewayStub.Reply;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

@Tag("risk-infra-errors")
@ExtendWith(OutputCaptureExtension.class)
class RestClientPaymentGatewayTest {

    private static final GatewayStub STUB = GatewayStub.start();
    private static final Duration READ_TIMEOUT = Duration.ofMillis(200);
    private static final ChargeOrder ORDER = new ChargeOrder("pay-1", "inv-1", Money.parse("120.50"));
    private static final RefundOrder REFUND = new RefundOrder("ref-1", "ch_1", Money.parse("30.00"));

    @AfterAll
    static void stop() {
        STUB.close();
    }

    @BeforeEach
    void reset() {
        STUB.reset();
    }

    @Test
    @DisplayName("AC-1: списание — POST /v1/charges с Content-Type JSON, Idempotency-Key платежа и телом ТЗ")
    void ac1ChargeRequestContract() {
        GatewayReply<ChargeReply> reply = gateway("USD").charge(ORDER);

        assertEquals(GatewayReply.answered(new ChargeReply("ch_1", GatewayChargeStatus.SUCCEEDED, null)), reply);
        Recorded request = STUB.requests(GatewayStub.CHARGE).get(0);
        assertEquals("application/json", request.header("Content-Type"));
        assertEquals("pay-1", request.header("Idempotency-Key"));
        assertEquals("{\"merchantReference\":\"pay-1\",\"amount\":\"120.50\",\"currency\":\"USD\","
                + "\"description\":\"Invoice inv-1\"}", request.body());
        assertEquals(1, STUB.requests().size());
    }

    @Test
    @DisplayName("AC-2: валюта списания берётся из billing.gateway.currency")
    void ac2CurrencyFromSettings() {
        gateway("EUR").charge(ORDER);

        assertEquals("{\"merchantReference\":\"pay-1\",\"amount\":\"120.50\",\"currency\":\"EUR\","
                + "\"description\":\"Invoice inv-1\"}", STUB.requests(GatewayStub.CHARGE).get(0).body());
    }

    @Test
    @DisplayName("AC-23: возврат — POST /v1/refunds с Idempotency-Key возврата и телом chargeId, merchantReference, amount")
    void ac23RefundRequestContract() {
        GatewayReply<RefundReply> reply = gateway("USD").refund(REFUND);

        assertEquals(GatewayReply.answered(new RefundReply("re_1", GatewayRefundStatus.SUCCEEDED)), reply);
        Recorded request = STUB.requests(GatewayStub.REFUND).get(0);
        assertEquals("ref-1", request.header("Idempotency-Key"));
        assertEquals("application/json", request.header("Content-Type"));
        assertEquals("{\"chargeId\":\"ch_1\",\"merchantReference\":\"ref-1\",\"amount\":\"30.00\"}", request.body());
    }

    @Test
    @DisplayName("AC-38: 201 SUCCEEDED, PENDING, DECLINED — итог с chargeId и declineCode")
    void ac38AnsweredCharges() {
        STUB.script(GatewayStub.CHARGE,
                Reply.of(201, "{\"chargeId\":\"ch_2\",\"status\":\"PENDING\",\"declineCode\":null,\"extra\":1}"),
                Reply.of(201, "{\"chargeId\":\"ch_3\",\"status\":\"DECLINED\",\"declineCode\":\"insufficient_funds\"}"),
                Reply.of(201, "{\"chargeId\":\"" + "c".repeat(200) + "\",\"status\":\"DECLINED\",\"declineCode\":\""
                        + "d".repeat(200) + "\"}"));
        RestClientPaymentGateway gateway = gateway("USD");

        assertEquals(GatewayReply.answered(new ChargeReply("ch_2", GatewayChargeStatus.PENDING, null)),
                gateway.charge(ORDER));
        assertEquals(GatewayReply.answered(new ChargeReply("ch_3", GatewayChargeStatus.DECLINED, "insufficient_funds")),
                gateway.charge(ORDER));
        assertEquals(GatewayReply.answered(new ChargeReply("c".repeat(200), GatewayChargeStatus.DECLINED,
                "d".repeat(200))), gateway.charge(ORDER));
    }

    @ParameterizedTest(name = "AC-38: {0} на списание и возврат — отказ без повтора")
    @ValueSource(ints = {400, 409, 422})
    void ac38Rejections(int status) {
        STUB.always(GatewayStub.CHARGE, Reply.of(status, "{\"error\":\"rejected\"}"))
                .always(GatewayStub.REFUND, Reply.of(status, ""));

        assertEquals(GatewayReply.rejected(status), gateway("USD").charge(ORDER));
        assertEquals(GatewayReply.rejected(status), gateway("USD").refund(REFUND));
    }

    @ParameterizedTest(name = "AC-38: {0} на POST — временная ошибка")
    @ValueSource(ints = {200, 202, 301, 401, 403, 404, 429, 500, 502, 503, 504})
    void ac38TransientStatuses(int status) {
        STUB.always(GatewayStub.CHARGE, Reply.of(status, GatewayStub.CHARGE_SUCCEEDED.body()))
                .always(GatewayStub.REFUND, Reply.of(status, GatewayStub.REFUND_SUCCEEDED.body()));

        assertEquals(GatewayReply.unavailable(), gateway("USD").charge(ORDER));
        assertEquals(GatewayReply.unavailable(), gateway("USD").refund(REFUND));
    }

    @Test
    @Tag("risk-storage")
    @DisplayName("AC-38: 201 с нечитаемым телом, неизвестным статусом, пустым или длинным chargeId и declineCode — временная ошибка")
    void ac38UnusableCreatedBodies() {
        List<String> bodies = List.of("not json", "", "[]", "null",
                "{\"chargeId\":\"ch_1\",\"status\":\"REFUNDED\"}",
                "{\"chargeId\":\"ch_1\"}",
                "{\"chargeId\":\"\",\"status\":\"SUCCEEDED\"}",
                "{\"chargeId\":\"  \",\"status\":\"SUCCEEDED\"}",
                "{\"status\":\"SUCCEEDED\"}",
                "{\"chargeId\":\"" + "c".repeat(201) + "\",\"status\":\"SUCCEEDED\"}",
                "{\"chargeId\":\"ch_1\",\"status\":\"DECLINED\",\"declineCode\":\"" + "d".repeat(201) + "\"}");
        RestClientPaymentGateway gateway = gateway("USD");

        for (String body : bodies) {
            STUB.script(GatewayStub.CHARGE, Reply.of(201, body));
            assertEquals(GatewayReply.unavailable(), gateway.charge(ORDER), body);
        }
    }

    @Test
    @DisplayName("AC-38: возврат — 201 SUCCEEDED и FAILED; пустой, длинный refundId и неизвестный статус — временная ошибка")
    void ac38RefundBodies() {
        STUB.script(GatewayStub.REFUND,
                Reply.of(201, "{\"refundId\":\"re_2\",\"status\":\"FAILED\"}"),
                Reply.of(201, "{\"refundId\":\"" + "r".repeat(200) + "\",\"status\":\"SUCCEEDED\"}"),
                Reply.of(201, "{\"refundId\":\"\",\"status\":\"SUCCEEDED\"}"),
                Reply.of(201, "{\"refundId\":\"" + "r".repeat(201) + "\",\"status\":\"SUCCEEDED\"}"),
                Reply.of(201, "{\"refundId\":\"re_3\",\"status\":\"PENDING\"}"),
                Reply.of(201, "broken"));
        RestClientPaymentGateway gateway = gateway("USD");

        assertEquals(GatewayReply.answered(new RefundReply("re_2", GatewayRefundStatus.FAILED)), gateway.refund(REFUND));
        assertEquals(GatewayReply.answered(new RefundReply("r".repeat(200), GatewayRefundStatus.SUCCEEDED)),
                gateway.refund(REFUND));
        for (int index = 0; index < 4; index++) {
            assertEquals(GatewayReply.unavailable(), gateway.refund(REFUND));
        }
    }

    @Test
    @Tag("risk-time")
    @DisplayName("AC-38: таймаут ответа и отказ соединения — временная ошибка")
    void ac38TimeoutAndRefusedConnection() throws IOException {
        STUB.always(GatewayStub.CHARGE, GatewayStub.CHARGE_SUCCEEDED.delayed(Duration.ofMillis(800)))
                .always(GatewayStub.CHARGE_STATUS, GatewayStub.CHARGE_SUCCEEDED.delayed(Duration.ofMillis(800)));

        assertEquals(GatewayReply.unavailable(), gateway("USD").charge(ORDER));
        assertEquals(GatewayReply.unavailable(), gateway("USD").findCharge("pay-1"));

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        RestClientPaymentGateway refused = new RestClientPaymentGateway(GatewayHttpClients.create(
                "http://127.0.0.1:" + closedPort, Duration.ofSeconds(1), READ_TIMEOUT),
                new GatewayResponseParser(JsonMapper.builder().build()), JsonMapper.builder().build(), "USD");
        assertEquals(GatewayReply.unavailable(), refused.charge(ORDER));
        assertEquals(GatewayReply.unavailable(), refused.findRefund("ref-1"));
    }

    @Test
    @DisplayName("AC-38: запрос статуса — 200 итог, 404 не создавалось, прочее без изменений; запрос по merchantReference")
    void ac38StatusLookups() {
        STUB.script(GatewayStub.CHARGE_STATUS,
                Reply.of(200, "{\"chargeId\":\"ch_7\",\"status\":\"SUCCEEDED\",\"declineCode\":null}"),
                Reply.of(404, ""), Reply.of(503, ""), Reply.of(201, GatewayStub.CHARGE_SUCCEEDED.body()),
                Reply.of(200, "{\"chargeId\":\"ch_7\",\"status\":\"UNKNOWN\"}"));
        STUB.script(GatewayStub.REFUND_STATUS,
                Reply.of(200, "{\"refundId\":\"re_7\",\"status\":\"SUCCEEDED\"}"),
                Reply.of(404, ""), Reply.of(500, ""), Reply.of(200, "{}"));
        RestClientPaymentGateway gateway = gateway("USD");

        assertEquals(GatewayReply.answered(new ChargeReply("ch_7", GatewayChargeStatus.SUCCEEDED, null)),
                gateway.findCharge("pay-1"));
        assertEquals(GatewayReply.notFound(), gateway.findCharge("pay-1"));
        assertEquals(GatewayReply.unavailable(), gateway.findCharge("pay-1"));
        assertEquals(GatewayReply.unavailable(), gateway.findCharge("pay-1"));
        assertEquals(GatewayReply.unavailable(), gateway.findCharge("pay-1"));
        assertEquals(GatewayReply.answered(new RefundReply("re_7", GatewayRefundStatus.SUCCEEDED)),
                gateway.findRefund("ref-1"));
        assertEquals(GatewayReply.notFound(), gateway.findRefund("ref-1"));
        assertEquals(GatewayReply.unavailable(), gateway.findRefund("ref-1"));
        assertEquals(GatewayReply.unavailable(), gateway.findRefund("ref-1"));
        Recorded lookup = STUB.requests(GatewayStub.CHARGE_STATUS).get(0);
        assertEquals("merchantReference=pay-1", lookup.query());
        assertEquals("", lookup.body());
        assertNull(lookup.header("Idempotency-Key"));
        assertEquals("merchantReference=ref-1", STUB.requests(GatewayStub.REFUND_STATUS).get(0).query());
        assertEquals(9, STUB.requests().size());
    }

    @Test
    @DisplayName("AC-7: временный сбой шлюза пишет в журнал операцию, код или вид ошибки и идентификатор, без тела")
    void ac7TransientFailuresAreLogged(CapturedOutput output) throws IOException {
        STUB.script(GatewayStub.CHARGE, Reply.of(503, "{\"secret\":\"body-text\"}"));
        RestClientPaymentGateway gateway = gateway("USD");

        gateway.charge(ORDER);
        gateway.charge(ORDER);
        gateway.findRefund("ref-9");
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        new RestClientPaymentGateway(GatewayHttpClients.create("http://127.0.0.1:" + closedPort,
                Duration.ofSeconds(1), READ_TIMEOUT), new GatewayResponseParser(JsonMapper.builder().build()),
                JsonMapper.builder().build(), "USD").findCharge("pay-7");

        String log = output.getOut();
        assertEquals(1, log.split("payment gateway POST /v1/charges for pay-1 answered HTTP 503: outcome unknown",
                -1).length - 1, log);
        assertEquals(false, log.contains("body-text"));
        assertEquals(false, log.contains("for ref-9"));
        assertEquals(true, log.contains("payment gateway GET /v1/charges for pay-7 failed: ResourceAccessException"),
                log);
    }

    private static RestClientPaymentGateway gateway(String currency) {
        JsonMapper json = JsonMapper.builder().build();
        return new RestClientPaymentGateway(GatewayHttpClients.create(STUB.baseUrl(), Duration.ofSeconds(1),
                READ_TIMEOUT), new GatewayResponseParser(json), json, currency);
    }
}
