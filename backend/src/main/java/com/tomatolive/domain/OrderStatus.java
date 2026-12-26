package com.tomatolive.domain;

public enum OrderStatus {
    // Phase 1 dispatch statuses (preserved for backward compatibility)
    CREATED,
    PENDING_ASSIGNMENT,
    PREPARING,
    READY_FOR_PICKUP,
    ASSIGNED,
    // Phase 2 strict order lifecycle: PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED
    PLACED,
    ACCEPTED,
    READY,
    PICKED_UP,
    DELIVERED,
    CANCELLED
}
