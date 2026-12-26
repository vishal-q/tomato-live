package com.tomatolive.domain;

import java.time.Instant;

public record UserAccount(
        String id,
        String email,
        String passwordHash,
        String displayName,
        UserRole role,
        String customerId,
        String restaurantId,
        String riderId,
        boolean active,
        Instant createdAt,
        Instant updatedAt
) {}
