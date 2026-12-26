package com.tomatolive.domain;

import java.time.Instant;

public record IdempotencyRecord(
        String idempotencyKey,
        String requestScope,
        String requestHash,
        String status,
        Integer responseCode,
        String responseBody,
        Instant createdAt,
        Instant updatedAt,
        Instant expiresAt
) {}
