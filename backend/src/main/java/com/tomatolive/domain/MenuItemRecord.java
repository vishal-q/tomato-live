package com.tomatolive.domain;

import java.time.Instant;

public record MenuItemRecord(
        String id,
        String restaurantId,
        String name,
        String category,
        String description,
        long priceCents,
        String currency,
        boolean vegetarian,
        boolean available,
        Instant createdAt,
        Instant updatedAt
) {}
