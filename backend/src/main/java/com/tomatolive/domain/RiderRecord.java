package com.tomatolive.domain;

import java.time.Instant;

/**
 * Immutable Rider domain record stored in Turso (libSQL).
 * Live GPS coordinates are intentionally excluded — they live strictly in Redis GEO.
 */
public record RiderRecord(
        String id,
        String displayName,
        RiderStatus status,
        int activeOrders,
        int maxCapacity,
        long version,
        Instant createdAt,
        Instant updatedAt
) {
    public boolean hasAvailableCapacity() {
        return status == RiderStatus.AVAILABLE && activeOrders < maxCapacity;
    }
}
