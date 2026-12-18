package com.example.billing.adapter.gateway;

import com.example.billing.application.ChargeReply;
import com.example.billing.application.GatewayChargeStatus;
import com.example.billing.application.GatewayRefundStatus;
import com.example.billing.application.GatewayReply;
import com.example.billing.application.RefundReply;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Classifies gateway responses: a known body on the expected status is an answer, 400, 409 and 422 of a create call
 * are rejections, 404 of a lookup means "never created", and everything else is a transient failure.
 */
public class GatewayResponseParser {

    private static final Logger LOG = LoggerFactory.getLogger(GatewayResponseParser.class);
    private static final int OK = 200;
    private static final int CREATED = 201;
    private static final int NOT_FOUND = 404;
    private static final Set<Integer> REJECTED = Set.of(400, 409, 422);
    private static final int MAX_TEXT_LENGTH = 200;

    private final JsonMapper json;

    public GatewayResponseParser(JsonMapper json) {
        this.json = json;
    }

    public GatewayReply<ChargeReply> createdCharge(int status, InputStream body) {
        return status == CREATED ? read(body, ChargeBody.class, ChargeBody::toReply) : rejectedOrTransient(status);
    }

    public GatewayReply<ChargeReply> foundCharge(int status, InputStream body) {
        return status == OK ? read(body, ChargeBody.class, ChargeBody::toReply) : notFoundOrTransient(status);
    }

    public GatewayReply<RefundReply> createdRefund(int status, InputStream body) {
        return status == CREATED ? read(body, RefundBody.class, RefundBody::toReply) : rejectedOrTransient(status);
    }

    public GatewayReply<RefundReply> foundRefund(int status, InputStream body) {
        return status == OK ? read(body, RefundBody.class, RefundBody::toReply) : notFoundOrTransient(status);
    }

    private static <T> GatewayReply<T> rejectedOrTransient(int status) {
        return REJECTED.contains(status) ? GatewayReply.rejected(status) : GatewayReply.unavailable();
    }

    private static <T> GatewayReply<T> notFoundOrTransient(int status) {
        return status == NOT_FOUND ? GatewayReply.notFound() : GatewayReply.unavailable();
    }

    private <B, T> GatewayReply<T> read(InputStream body, Class<B> type, Function<B, Optional<T>> toReply) {
        try {
            return Optional.ofNullable(json.readValue(body, type))
                    .flatMap(toReply)
                    .map(GatewayReply::answered)
                    .orElseGet(GatewayReply::unavailable);
        } catch (JacksonException ex) {
            LOG.warn("gateway response body is not a readable {}", type.getSimpleName());
            return GatewayReply.unavailable();
        }
    }

    private static boolean isIdentifier(String value) {
        return value != null && !value.isBlank() && value.length() <= MAX_TEXT_LENGTH;
    }

    private static boolean fitsOptionalText(String value) {
        return value == null || value.length() <= MAX_TEXT_LENGTH;
    }

    private static <E extends Enum<E>> Optional<E> known(Class<E> type, String raw) {
        return Arrays.stream(type.getEnumConstants()).filter(constant -> constant.name().equals(raw)).findFirst();
    }

    record ChargeBody(String chargeId, String status, String declineCode) {

        Optional<ChargeReply> toReply() {
            return known(GatewayChargeStatus.class, status)
                    .filter(parsed -> isIdentifier(chargeId) && fitsOptionalText(declineCode))
                    .map(parsed -> new ChargeReply(chargeId, parsed, declineCode));
        }
    }

    record RefundBody(String refundId, String status) {

        Optional<RefundReply> toReply() {
            return known(GatewayRefundStatus.class, status)
                    .filter(parsed -> isIdentifier(refundId))
                    .map(parsed -> new RefundReply(refundId, parsed));
        }
    }
}
