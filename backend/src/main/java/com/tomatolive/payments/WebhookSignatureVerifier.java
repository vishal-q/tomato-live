package com.tomatolive.payments;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Verifies HMAC-SHA256 payment webhook signatures using constant-time comparison.
 *
 * Supports:
 *   - Phase 1 legacy header format (X-Tomato-Signature: <hex> or sha256=<hex>)
 *   - Phase 3 required header format (X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256>)
 *     signed strictly over "<t>.<exact raw request body>" with timestamp tolerance.
 */
@Service
public class WebhookSignatureVerifier {

    private static final String HMAC_ALG = "HmacSHA256";
    private final String webhookSecret;
    private final long toleranceSeconds;

    public WebhookSignatureVerifier(String webhookSecret) {
        this(webhookSecret, 300L);
    }

    @Autowired
    public WebhookSignatureVerifier(
            @Value("${tomato.payments.webhook-secret:}") String webhookSecret,
            @Value("${tomato.payments.webhook-tolerance-seconds:300}") long toleranceSeconds
    ) {
        this.webhookSecret = webhookSecret == null ? "" : webhookSecret.trim();
        this.toleranceSeconds = Math.max(1L, toleranceSeconds);
    }

    public long getToleranceSeconds() {
        return toleranceSeconds;
    }

    public boolean verify(String rawPayload, String providedSignatureHeader) {
        if (webhookSecret.isBlank() || rawPayload == null || providedSignatureHeader == null || providedSignatureHeader.isBlank()) {
            return false;
        }
        String normalized = providedSignatureHeader.trim();
        if (normalized.startsWith("sha256=")) {
            normalized = normalized.substring("sha256=".length());
        }
        String expected = computeHex(rawPayload);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                normalized.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)
        );
    }

    /**
     * Verifies Phase 3 X-Signature header format: {@code t=<unix seconds>,v1=<hex HMAC-SHA256>}
     * against {@code <t>.<exact raw request body>} with constant-time comparison and timestamp tolerance.
     */
    public VerificationResult verifyTimestamped(String rawPayload, String xSignatureHeader, Instant now) {
        if (webhookSecret.isBlank()) {
            return VerificationResult.failure("Webhook secret is not configured", 0L);
        }
        if (rawPayload == null || xSignatureHeader == null || xSignatureHeader.isBlank()) {
            return VerificationResult.failure("Missing X-Signature header or payload", 0L);
        }

        Long timestamp = null;
        String providedV1 = null;
        for (String part : xSignatureHeader.split(",")) {
            String trimmed = part.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0 || eq == trimmed.length() - 1) {
                continue;
            }
            String key = trimmed.substring(0, eq).trim();
            String val = trimmed.substring(eq + 1).trim();
            if ("t".equals(key)) {
                try {
                    timestamp = Long.parseLong(val);
                } catch (NumberFormatException ex) {
                    return VerificationResult.failure("Invalid timestamp in X-Signature header", 0L);
                }
            } else if ("v1".equals(key)) {
                providedV1 = val.toLowerCase(Locale.ROOT);
            }
        }

        if (timestamp == null || providedV1 == null || providedV1.isBlank()) {
            return VerificationResult.failure("X-Signature must contain t=<unix> and v1=<hex>", 0L);
        }

        long nowSeconds = (now == null ? Instant.now() : now).getEpochSecond();
        if (Math.abs(nowSeconds - timestamp) > toleranceSeconds) {
            return VerificationResult.failure("Webhook timestamp expired or outside tolerance window", timestamp);
        }

        String signedPayload = timestamp + "." + rawPayload;
        String expected = computeHex(signedPayload);
        boolean matches = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                providedV1.getBytes(StandardCharsets.UTF_8)
        );
        if (!matches) {
            return VerificationResult.failure("Invalid HMAC-SHA256 webhook signature", timestamp);
        }
        return VerificationResult.ok(timestamp);
    }

    /**
     * Generates an exact Phase 3 {@code X-Signature} header value for server-side simulation and tests.
     */
    public String buildTimestampedHeader(long unixSeconds, String rawPayload) {
        String sig = computeHex(unixSeconds + "." + rawPayload);
        return "t=" + unixSeconds + ",v1=" + sig;
    }

    public String computeHex(String rawPayload) {
        if (webhookSecret.isBlank()) {
            throw new IllegalStateException("PAYMENT_WEBHOOK_SECRET is not configured");
        }
        try {
            Mac mac = Mac.getInstance(HMAC_ALG);
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), HMAC_ALG));
            return HexFormat.of().formatHex(mac.doFinal(rawPayload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", ex);
        }
    }

    public record VerificationResult(boolean valid, String error, long timestampSeconds) {
        static VerificationResult ok(long timestampSeconds) {
            return new VerificationResult(true, null, timestampSeconds);
        }

        static VerificationResult failure(String error, long timestampSeconds) {
            return new VerificationResult(false, error, timestampSeconds);
        }
    }
}
