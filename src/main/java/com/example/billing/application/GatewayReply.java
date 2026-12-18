package com.example.billing.application;

/**
 * Classified answer of one gateway call: a parsed body, a rejection without retry, "never created" of a status
 * lookup, or a transient failure whose outcome is unknown. {@code body} is present only for {@code ANSWERED}.
 */
public record GatewayReply<T>(
        Outcome outcome,
        T body,
        int httpStatus
) {

    public enum Outcome {
        ANSWERED,
        REJECTED,
        NOT_FOUND,
        UNAVAILABLE
    }

    public static <T> GatewayReply<T> answered(T body) {
        return new GatewayReply<>(Outcome.ANSWERED, body, 0);
    }

    public static <T> GatewayReply<T> rejected(int httpStatus) {
        return new GatewayReply<>(Outcome.REJECTED, null, httpStatus);
    }

    public static <T> GatewayReply<T> notFound() {
        return new GatewayReply<>(Outcome.NOT_FOUND, null, 0);
    }

    public static <T> GatewayReply<T> unavailable() {
        return new GatewayReply<>(Outcome.UNAVAILABLE, null, 0);
    }

    public boolean isTransient() {
        return outcome == Outcome.UNAVAILABLE;
    }
}
