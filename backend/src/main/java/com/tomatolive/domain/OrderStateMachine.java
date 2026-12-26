package com.tomatolive.domain;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Authoritative Tomato Live order state machine enforcing legal transitions
 * for both Phase 1 dispatch orders and Phase 2 orders
 * (PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED, plus cancellation rules).
 */
public final class OrderStateMachine {

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED = new EnumMap<>(OrderStatus.class);

    static {
        // Phase 2 strict linear lifecycle
        ALLOWED.put(OrderStatus.PLACED, EnumSet.of(
                OrderStatus.ACCEPTED, OrderStatus.CANCELLED));
        ALLOWED.put(OrderStatus.ACCEPTED, EnumSet.of(
                OrderStatus.READY, OrderStatus.CANCELLED));
        ALLOWED.put(OrderStatus.READY, EnumSet.of(
                OrderStatus.PICKED_UP, OrderStatus.CANCELLED));

        // Phase 1 lifecycle (preserved intact)
        ALLOWED.put(OrderStatus.CREATED, EnumSet.of(
                OrderStatus.PENDING_ASSIGNMENT, OrderStatus.CANCELLED));
        ALLOWED.put(OrderStatus.PENDING_ASSIGNMENT, EnumSet.of(
                OrderStatus.PREPARING, OrderStatus.ASSIGNED, OrderStatus.CANCELLED));
        ALLOWED.put(OrderStatus.PREPARING, EnumSet.of(
                OrderStatus.READY_FOR_PICKUP, OrderStatus.ASSIGNED, OrderStatus.CANCELLED));
        ALLOWED.put(OrderStatus.READY_FOR_PICKUP, EnumSet.of(
                OrderStatus.ASSIGNED, OrderStatus.CANCELLED));
        ALLOWED.put(OrderStatus.ASSIGNED, EnumSet.of(
                OrderStatus.PICKED_UP, OrderStatus.DELIVERED, OrderStatus.CANCELLED));

        // Shared terminal progression
        ALLOWED.put(OrderStatus.PICKED_UP, EnumSet.of(
                OrderStatus.DELIVERED));
        ALLOWED.put(OrderStatus.DELIVERED, EnumSet.noneOf(OrderStatus.class));
        ALLOWED.put(OrderStatus.CANCELLED, EnumSet.noneOf(OrderStatus.class));
    }

    private OrderStateMachine() {}

    public static boolean canTransition(OrderStatus from, OrderStatus to) {
        if (from == null || to == null) {
            return false;
        }
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    public static void requireTransition(OrderStatus from, OrderStatus to) {
        if (!canTransition(from, to)) {
            throw new IllegalStateException("Illegal order transition from " + from + " to " + to);
        }
    }

    /**
     * Checks role-level authorization for transitioning an order between two statuses.
     * Ownership checks (matching customerId, restaurantId, riderId) must also be enforced by callers.
     */
    public static boolean isRoleAuthorized(UserRole role, OrderStatus from, OrderStatus to) {
        if (role == null || from == null || to == null || !canTransition(from, to)) {
            return false;
        }
        return switch (role) {
            case ADMIN -> true;
            // Customer can only cancel an order while it is still PLACED or CREATED (before restaurant accepts)
            case CUSTOMER -> to == OrderStatus.CANCELLED
                    && (from == OrderStatus.PLACED || from == OrderStatus.CREATED);
            // Restaurant manages kitchen acceptance/readiness and can cancel prior to READY pickup
            case RESTAURANT -> (from == OrderStatus.PLACED && (to == OrderStatus.ACCEPTED || to == OrderStatus.CANCELLED))
                    || (from == OrderStatus.ACCEPTED && (to == OrderStatus.READY || to == OrderStatus.CANCELLED))
                    || (from == OrderStatus.PENDING_ASSIGNMENT && to == OrderStatus.PREPARING)
                    || (from == OrderStatus.PREPARING && to == OrderStatus.READY_FOR_PICKUP);
            // Rider handles pickup and final delivery only (cannot accept kitchen orders or cancel)
            case RIDER -> (to == OrderStatus.PICKED_UP && (from == OrderStatus.READY || from == OrderStatus.ASSIGNED))
                    || (to == OrderStatus.DELIVERED && (from == OrderStatus.PICKED_UP || from == OrderStatus.ASSIGNED));
        };
    }
}
