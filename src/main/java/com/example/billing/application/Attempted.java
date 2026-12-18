package com.example.billing.application;

/**
 * Last gateway reply of an operation and the number of calls made to get it.
 */
public record Attempted<T>(
        GatewayReply<T> reply,
        int attempts
) {
}
