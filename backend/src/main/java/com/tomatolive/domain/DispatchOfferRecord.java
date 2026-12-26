package com.tomatolive.domain;

import java.time.Instant;

public record DispatchOfferRecord(
        String id,
        String orderId,
        String riderId,
        String reservationId,
        double distanceKm,
        String status,
        Instant expiresAt,
        Instant respondedAt,
        long version,
        Instant createdAt
) {
    public boolean isExpiredAt(Instant now) {
        return !now.isBefore(expiresAt);
    }
}
