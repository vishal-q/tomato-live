package com.tomatolive.domain;

public enum PaymentStatus {
    PENDING,
    /** Phase 3 canonical success status. */
    SUCCESS,
    /** Phase 1 legacy success status preserved for backward compatibility. */
    SUCCEEDED,
    FAILED,
    REFUNDED;

    public boolean isPaid() {
        return this == SUCCESS || this == SUCCEEDED;
    }
}
