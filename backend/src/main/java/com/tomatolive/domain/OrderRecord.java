package com.tomatolive.domain;

import java.time.Instant;

/**
 * Immutable Order domain record mapped from libSQL rows (no ORM/JPA annotations).
 */
public record OrderRecord(
        String id,
        String customerId,
        String restaurantId,
        String assignedRiderId,
        OrderStatus status,
        long totalCents,
        String currency,
        String deliveryAddress,
        long version,
        Instant createdAt,
        Instant updatedAt
) {}
