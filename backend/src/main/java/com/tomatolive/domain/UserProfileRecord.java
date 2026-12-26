package com.tomatolive.domain;

import java.time.Instant;

/**
 * Safe user profile projection omitting password hashes.
 */
public record UserProfileRecord(
        String id,
        String email,
        String displayName,
        UserRole role,
        String phone,
        String defaultAddress,
        String customerId,
        String restaurantId,
        String riderId,
        boolean active,
        Instant createdAt,
        Instant updatedAt
) {}
