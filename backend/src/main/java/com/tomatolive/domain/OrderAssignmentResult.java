package com.tomatolive.domain;

import java.time.Instant;

public record OrderAssignmentResult(
        boolean assigned,
        String assignmentId,
        String reservationId,
        String orderId,
        String riderId,
        String failureReason,
        Instant timestamp
) {
    public static OrderAssignmentResult success(
            String assignmentId,
            String reservationId,
            String orderId,
            String riderId,
            Instant timestamp
    ) {
        return new OrderAssignmentResult(true, assignmentId, reservationId, orderId, riderId, null, timestamp);
    }

    public static OrderAssignmentResult conflict(String orderId, String riderId, String reason, Instant timestamp) {
        return new OrderAssignmentResult(false, null, null, orderId, riderId, reason, timestamp);
    }
}
