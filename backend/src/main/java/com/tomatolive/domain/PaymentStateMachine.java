package com.tomatolive.domain;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Enforces legal payment state transitions:
 *   PENDING -> SUCCESS | FAILED
 *   FAILED  -> PENDING (retry initiation) | SUCCESS (verified webhook retry)
 *   SUCCESS -> REFUNDED
 *   REFUNDED -> terminal
 */
public final class PaymentStateMachine {

    private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED = new EnumMap<>(PaymentStatus.class);

    static {
        ALLOWED.put(PaymentStatus.PENDING, EnumSet.of(
                PaymentStatus.SUCCESS, PaymentStatus.SUCCEEDED, PaymentStatus.FAILED));
        ALLOWED.put(PaymentStatus.FAILED, EnumSet.of(
                PaymentStatus.PENDING, PaymentStatus.SUCCESS, PaymentStatus.SUCCEEDED));
        ALLOWED.put(PaymentStatus.SUCCESS, EnumSet.of(PaymentStatus.REFUNDED));
        ALLOWED.put(PaymentStatus.SUCCEEDED, EnumSet.of(PaymentStatus.REFUNDED));
        ALLOWED.put(PaymentStatus.REFUNDED, EnumSet.noneOf(PaymentStatus.class));
    }

    private PaymentStateMachine() {}

    public static boolean canTransition(PaymentStatus from, PaymentStatus to) {
        if (from == null || to == null) {
            return false;
        }
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    public static void requireTransition(PaymentStatus from, PaymentStatus to) {
        if (!canTransition(from, to)) {
            throw new IllegalStateException("Illegal payment transition from " + from + " to " + to);
        }
    }
}
