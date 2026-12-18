package com.example.billing.application;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Scripted gateway: each operation answers from its queue, then with its default reply; every call is recorded.
 */
public final class FakePaymentGateway implements PaymentGateway {

    public final Script<ChargeReply> charges = new Script<>(
            GatewayReply.answered(new ChargeReply("ch_1", GatewayChargeStatus.SUCCEEDED, null)));
    public final Script<ChargeReply> chargeLookups = new Script<>(GatewayReply.notFound());
    public final Script<RefundReply> refunds = new Script<>(
            GatewayReply.answered(new RefundReply("re_1", GatewayRefundStatus.SUCCEEDED)));
    public final Script<RefundReply> refundLookups = new Script<>(GatewayReply.notFound());

    public final List<ChargeOrder> chargeOrders = new ArrayList<>();
    public final List<String> chargeLookupIds = new ArrayList<>();
    public final List<RefundOrder> refundOrders = new ArrayList<>();
    public final List<String> refundLookupIds = new ArrayList<>();

    @Override
    public GatewayReply<ChargeReply> charge(ChargeOrder order) {
        chargeOrders.add(order);
        return charges.next();
    }

    @Override
    public GatewayReply<ChargeReply> findCharge(String paymentId) {
        chargeLookupIds.add(paymentId);
        return chargeLookups.next();
    }

    @Override
    public GatewayReply<RefundReply> refund(RefundOrder order) {
        refundOrders.add(order);
        return refunds.next();
    }

    @Override
    public GatewayReply<RefundReply> findRefund(String refundId) {
        refundLookupIds.add(refundId);
        return refundLookups.next();
    }

    public int totalCalls() {
        return chargeOrders.size() + chargeLookupIds.size() + refundOrders.size() + refundLookupIds.size();
    }

    /**
     * Replies of one operation: queued replies first, then the default; an optional action runs on every call.
     */
    public static final class Script<T> {

        private final Deque<GatewayReply<T>> queued = new ArrayDeque<>();
        private GatewayReply<T> fallback;
        private Runnable onCall = () -> { };

        Script(GatewayReply<T> fallback) {
            this.fallback = fallback;
        }

        @SafeVarargs
        public final Script<T> then(GatewayReply<T>... replies) {
            queued.addAll(List.of(replies));
            return this;
        }

        public Script<T> always(GatewayReply<T> reply) {
            this.fallback = reply;
            return this;
        }

        public Script<T> onCall(Runnable action) {
            this.onCall = action;
            return this;
        }

        GatewayReply<T> next() {
            onCall.run();
            return queued.isEmpty() ? fallback : queued.poll();
        }
    }
}
