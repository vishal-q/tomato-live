package com.tomatolive.domain;

import java.time.Instant;

public record RestaurantRecord(
        String id,
        String name,
        String cuisine,
        String address,
        boolean open,
        double pickupLatitude,
        double pickupLongitude,
        Instant createdAt,
        Instant updatedAt
) {}
