package com.tomatolive.domain;

import java.time.Instant;

public record OfferRecord(
        String id,
        String code,
        String title,
        String description,
        String discountType,
        long discountValue,
        long minOrderCents,
        Long maxDiscountCents,
        Integer usageLimit,
        int usedCount,
        boolean active,
        Instant validFrom,
        Instant validUntil,
        long version,
        Instant createdAt,
        Instant updatedAt
) {
    public long computeDiscountCents(long subtotalCents, Instant now) {
        if (!active || now.isBefore(validFrom) || now.isAfter(validUntil)) {
            return 0L;
        }
        if (usageLimit != null && usedCount >= usageLimit) {
            return 0L;
        }
        if (subtotalCents < minOrderCents) {
            return 0L;
        }
        long raw = "PERCENT".equals(discountType)
                ? (subtotalCents * discountValue) / 100L
                : discountValue;
        long capped = maxDiscountCents == null ? raw : Math.min(raw, maxDiscountCents);
        return Math.max(0L, Math.min(capped, subtotalCents));
    }
}
