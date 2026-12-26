package com.tomatolive.repository;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.OrderAssignmentResult;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/**
 * Concurrency-safe order assignment repository using an interactive IMMEDIATE transaction
 * with atomic conditional UPDATE checks on both rider capacity and order state.
 */
@Repository
public class OrderAssignmentRepository {

    private static final Duration DEFAULT_RESERVATION_TTL = Duration.ofMinutes(2);

    private final SqlDatabaseClient db;

    public OrderAssignmentRepository(SqlDatabaseClient db) {
        this.db = db;
    }

    /**
     * Atomically reserves rider capacity, assigns the order, and writes both the
     * {@code rider_capacity_reservations} and {@code order_assignments} rows.
     * If either conditional update affects 0 rows, the entire transaction is rolled back.
     */
    public OrderAssignmentResult assignOrderAtomically(
            String orderId,
            long expectedOrderVersion,
            String riderId,
            long expectedRiderVersion,
            Instant now
    ) {
        String nowIso = now.toString();
        String expiresIso = now.plus(DEFAULT_RESERVATION_TTL).toString();
        String assignmentId = UUID.randomUUID().toString();
        String reservationId = UUID.randomUUID().toString();

        return db.inTransaction(tx -> {
            // 1. Conditionally reserve one slot on the rider
            SqlResult riderUpdate = tx.execute(SqlStatement.of("""
                    UPDATE riders
                    SET active_orders = active_orders + 1,
                        version = version + 1,
                        updated_at = ?
                    WHERE id = ?
                      AND status = 'AVAILABLE'
                      AND active_orders < max_capacity
                      AND version = ?
                    """,
                    SqlParameter.text(nowIso),
                    SqlParameter.text(riderId),
                    SqlParameter.integer(expectedRiderVersion)
            ));
            if (riderUpdate.affectedRowCount() != 1L) {
                tx.rollback();
                return OrderAssignmentResult.conflict(
                        orderId, riderId, "Rider unavailable, at capacity, or version conflict", now);
            }

            // 2. Conditionally claim the order only if still PENDING_ASSIGNMENT at expected version
            SqlResult orderUpdate = tx.execute(SqlStatement.of("""
                    UPDATE orders
                    SET status = 'ASSIGNED',
                        assigned_rider_id = ?,
                        version = version + 1,
                        updated_at = ?
                    WHERE id = ?
                      AND status = 'PENDING_ASSIGNMENT'
                      AND assigned_rider_id IS NULL
                      AND version = ?
                    """,
                    SqlParameter.text(riderId),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(orderId),
                    SqlParameter.integer(expectedOrderVersion)
            ));
            if (orderUpdate.affectedRowCount() != 1L) {
                tx.rollback();
                return OrderAssignmentResult.conflict(
                        orderId, riderId, "Order already assigned, invalid status, or version conflict", now);
            }

            // 3. Persist reservation row (partial UNIQUE index prevents double active reservation)
            tx.execute(SqlStatement.of("""
                    INSERT INTO rider_capacity_reservations (
                        id, rider_id, order_id, status, expires_at, created_at, updated_at
                    ) VALUES (?, ?, ?, 'COMMITTED', ?, ?, ?)
                    """,
                    SqlParameter.text(reservationId),
                    SqlParameter.text(riderId),
                    SqlParameter.text(orderId),
                    SqlParameter.text(expiresIso),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(nowIso)
            ));

            // 4. Persist assignment row (partial UNIQUE index prevents double active assignment)
            tx.execute(SqlStatement.of("""
                    INSERT INTO order_assignments (
                        id, order_id, rider_id, status, assigned_at
                    ) VALUES (?, ?, ?, 'ASSIGNED', ?)
                    """,
                    SqlParameter.text(assignmentId),
                    SqlParameter.text(orderId),
                    SqlParameter.text(riderId),
                    SqlParameter.text(nowIso)
            ));

            return OrderAssignmentResult.success(assignmentId, reservationId, orderId, riderId, now);
        });
    }
}
