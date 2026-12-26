package com.tomatolive.payments;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WebhookSignatureVerifierTest {

    @Test
    void verifiesValidHmacSignatureAndRejectsTamperedPayload() {
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier("test-secret-for-unit-test-only");
        String payload = "{\"eventId\":\"evt_1\",\"orderId\":\"ord_1\",\"status\":\"SUCCEEDED\"}";
        String signature = "sha256=" + verifier.computeHex(payload);

        assertThat(verifier.verify(payload, signature)).isTrue();
        assertThat(verifier.verify(payload + " ", signature)).isFalse();
        assertThat(verifier.verify(payload, "sha256=deadbeef")).isFalse();
    }

    @Test
    void rejectsWhenSecretIsMissing() {
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier("");
        assertThat(verifier.verify("{\"eventId\":\"evt_1\"}", "sha256=abc")).isFalse();
    }
}
