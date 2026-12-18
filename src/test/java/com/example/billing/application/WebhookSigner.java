package com.example.billing.application;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Signs webhook bodies the way the gateway does: HMAC-SHA256 of {@code t}, a dot and the raw body, lowercase hex.
 */
public final class WebhookSigner {

    public static final long T0_SECONDS = 1804680000L;

    private WebhookSigner() {
    }

    public static String header(long timestamp, String body) {
        return header(timestamp, body, PaymentTestFixture.SECRET);
    }

    public static String header(long timestamp, String body, String secret) {
        return "t=" + timestamp + ",v1=" + signature(Long.toString(timestamp), body, secret);
    }

    public static String signature(String timestamp, String body, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static String event(String eventId, String type, String chargeId, String merchantReference) {
        return "{\"eventId\":\"" + eventId + "\",\"type\":\"" + type + "\",\"chargeId\":\"" + chargeId
                + "\",\"merchantReference\":\"" + merchantReference + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\","
                + "\"declineCode\":null}";
    }
}
