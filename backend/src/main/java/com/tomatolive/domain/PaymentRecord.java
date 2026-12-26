package com.tomatolive.domain;

import java.time.Instant;

public record PaymentRecord(
        String id,
        String orderId,
        String providerPaymentId,
        String webhookEventId,
        long amountCents,
        String currency,
        PaymentStatus status,
        Instant createdAt,
        Instant updatedAt
) {}
