package com.example.billing.application;

/**
 * How a create request ended: a replay of an earlier request, an operation the gateway has not settled yet, or a
 * settled operation.
 */
public enum WriteOutcome {
    REPLAYED,
    PENDING,
    COMPLETED
}
