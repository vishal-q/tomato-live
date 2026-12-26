package com.tomatolive.domain;

import java.time.Instant;

public record OrderStatusHistoryRecord(
        String id,
        String orderId,
        String fromStatus,
        OrderStatus toStatus,
        String actorRole,
        String actorId,
        String note,
        Instant createdAt
) {}
