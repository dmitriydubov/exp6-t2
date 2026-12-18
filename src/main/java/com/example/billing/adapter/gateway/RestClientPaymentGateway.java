package com.example.billing.adapter.gateway;

import com.example.billing.application.ChargeOrder;
import com.example.billing.application.ChargeReply;
import com.example.billing.application.GatewayReply;
import com.example.billing.application.PaymentGateway;
import com.example.billing.application.RefundOrder;
import com.example.billing.application.RefundReply;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Payment gateway over HTTP: one call per method, the response is classified without status handlers, and timeouts,
 * refused and broken connections become transient failures.
 */
public class RestClientPaymentGateway implements PaymentGateway {

    private static final String CHARGES = "/v1/charges";
    private static final String REFUNDS = "/v1/refunds";
    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    private static final String MERCHANT_REFERENCE = "merchantReference";
    private static final String AMOUNT = "amount";

    private final RestClient client;
    private final GatewayResponseParser parser;
    private final JsonMapper json;
    private final String currency;

    public RestClientPaymentGateway(RestClient client, GatewayResponseParser parser, JsonMapper json, String currency) {
        this.client = client;
        this.parser = parser;
        this.json = json;
        this.currency = currency;
    }

    @Override
    public GatewayReply<ChargeReply> charge(ChargeOrder order) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put(MERCHANT_REFERENCE, order.paymentId());
        body.put(AMOUNT, order.amount().toString());
        body.put("currency", currency);
        body.put("description", "Invoice " + order.invoiceId());
        return post(CHARGES, order.paymentId(), body, parser::createdCharge);
    }

    @Override
    public GatewayReply<ChargeReply> findCharge(String paymentId) {
        return get(CHARGES, paymentId, parser::foundCharge);
    }

    @Override
    public GatewayReply<RefundReply> refund(RefundOrder order) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("chargeId", order.chargeId());
        body.put(MERCHANT_REFERENCE, order.refundId());
        body.put(AMOUNT, order.amount().toString());
        return post(REFUNDS, order.refundId(), body, parser::createdRefund);
    }

    @Override
    public GatewayReply<RefundReply> findRefund(String refundId) {
        return get(REFUNDS, refundId, parser::foundRefund);
    }

    private <T> GatewayReply<T> post(String path, String idempotencyKey, Map<String, String> body,
                                     ResponseClassifier<T> classifier) {
        return exchange(client.post()
                .uri(path)
                .header(IDEMPOTENCY_KEY, idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(json.writeValueAsBytes(body)), classifier);
    }

    private <T> GatewayReply<T> get(String path, String merchantReference, ResponseClassifier<T> classifier) {
        return exchange(client.get()
                .uri(uri -> uri.path(path).queryParam(MERCHANT_REFERENCE, merchantReference).build()), classifier);
    }

    private static <T> GatewayReply<T> exchange(RestClient.RequestHeadersSpec<?> request, ResponseClassifier<T> classifier) {
        try {
            return request.exchange((sent, response) ->
                    classifier.classify(response.getStatusCode().value(), response.getBody()));
        } catch (RestClientException ex) {
            return GatewayReply.unavailable();
        }
    }

    @FunctionalInterface
    private interface ResponseClassifier<T> {

        GatewayReply<T> classify(int status, InputStream body) throws IOException;
    }
}
