package com.example.billing.application;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Checks the {@code Gateway-Signature} header of a webhook: format, freshness of {@code t} against the clock, and the
 * HMAC-SHA256 of {@code t}, a dot and the raw body compared in constant time. Neither the secret nor the header is
 * ever put into an exception.
 */
public class WebhookSignatureVerifier {

    private static final String HEADER = "Gateway-Signature";
    private static final String ALGORITHM = "HmacSHA256";
    private static final Pattern HEADER_FORMAT = Pattern.compile("t=(\\d{1,18}),v1=([^,\\s]{1,128})");
    private static final HexFormat HEX = HexFormat.of();

    private final byte[] secret;
    private final Duration tolerance;
    private final Clock clock;

    public WebhookSignatureVerifier(String secret, Duration tolerance, Clock clock) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.tolerance = tolerance;
        this.clock = clock;
    }

    public void verify(String header, byte[] body) {
        Matcher parts = parse(header);
        String timestamp = parts.group(1);
        requireFresh(Long.parseLong(timestamp));
        requireSignature(timestamp, parts.group(2), body);
    }

    private static Matcher parse(String header) {
        return Optional.ofNullable(header)
                .map(HEADER_FORMAT::matcher)
                .filter(Matcher::matches)
                .orElseThrow(() -> BillingException.unauthorized("INVALID_SIGNATURE", HEADER));
    }

    private void requireFresh(long signedAtSeconds) {
        Instant now = clock.instant();
        Duration skew = Duration.ofSeconds(signedAtSeconds).minus(Duration.ofSeconds(now.getEpochSecond(), now.getNano()));
        if (skew.abs().compareTo(tolerance) > 0) {
            throw BillingException.unauthorized("STALE_SIGNATURE", "t");
        }
    }

    private void requireSignature(String timestamp, String signature, byte[] body) {
        byte[] expected = HEX.formatHex(hmac(timestamp, body)).getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expected, signature.getBytes(StandardCharsets.UTF_8))) {
            throw BillingException.unauthorized("INVALID_SIGNATURE", "v1");
        }
    }

    private byte[] hmac(String timestamp, byte[] body) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret, ALGORITHM));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(body);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("webhook signature algorithm is unavailable", ex);
        }
    }
}
