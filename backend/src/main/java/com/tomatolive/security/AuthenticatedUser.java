package com.tomatolive.security;

import com.tomatolive.domain.UserRole;

public record AuthenticatedUser(
        String userId,
        String email,
        String displayName,
        UserRole role,
        String customerId,
        String restaurantId,
        String riderId
) {}
