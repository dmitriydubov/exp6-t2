package com.example.billing.application;

/**
 * External payment gateway; every method is one HTTP call without retries.
 */
public interface PaymentGateway {

    GatewayReply<ChargeReply> charge(ChargeOrder order);

    GatewayReply<ChargeReply> findCharge(String paymentId);

    GatewayReply<RefundReply> refund(RefundOrder order);

    GatewayReply<RefundReply> findRefund(String refundId);
}
