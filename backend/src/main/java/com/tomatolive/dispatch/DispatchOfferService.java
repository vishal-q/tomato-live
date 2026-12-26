package com.tomatolive.dispatch;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.DispatchOfferRecord;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.sse.OrderEventHub;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Concurrency-safe 30-second rider dispatch offer manager.
 * Guarantees:
 *   - Only one PENDING offer per order (enforced by partial UNIQUE index).
 *   - Tentative rider capacity slot is reserved atomically when the offer is created.
 *   - Late acceptance after 30 seconds (expires_at <= now) is strictly rejected inside
 *     the BEGIN IMMEDIATE transaction.
 *   - Supports both Phase 1 (PENDING_ASSIGNMENT/PREPARING/READY_FOR_PICKUP -> ASSIGNED)
 *     and Phase 2 (READY stays READY with assigned_rider_id set so READY -> PICKED_UP -> DELIVERED
 *     continues seamlessly without double assignment).
 *   - Repeated acceptance by the winning rider is idempotent.
 *   - Rejected, expired, and cancelled offers atomically release reserved rider capacity.
 */
@Service
public class DispatchOfferService {

    public static final Duration OFFER_TTL = Duration.ofSeconds(30);

    private static final ObjectMapper OUTBOX_MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    private final SqlDatabaseClient db;
    private final RestaurantRepository restaurantRepository;
    private final DispatchEventPublisher dispatchPublisher;
    private final OrderEventHub eventHub;

    public DispatchOfferService(
            SqlDatabaseClient db,
            RestaurantRepository restaurantRepository,
            DispatchEventPublisher dispatchPublisher,
            OrderEventHub eventHub
    ) {
        this.db = db;
        this.restaurantRepository = restaurantRepository;
        this.dispatchPublisher = dispatchPublisher;
        this.eventHub = eventHub;
    }

    public Optional<DispatchOfferRecord> createOfferWithCapacityReservation(
            String orderId,
            String riderId,
            long expectedRiderVersion,
            double distanceKm,
            Instant now
    ) {
        String offerId = UUID.randomUUID().toString();
        String reservationId = UUID.randomUUID().toString();
        Instant expiresAt = now.plus(OFFER_TTL);
        String nowIso = now.toString();
        String expiresIso = expiresAt.toString();

        boolean created = db.inTransaction(tx -> {
            // Confirm order is still eligible for dispatch and has no active rider assignment
            Optional<SqlRow> orderRow = tx.execute(SqlStatement.of("""
                    SELECT status, assigned_rider_id
                    FROM orders
                    WHERE id = ?
                    """, SqlParameter.text(orderId))).firstRow();
            if (orderRow.isEmpty()) {
                tx.rollback();
                return false;
            }
            String orderStatus = orderRow.get().getString("status");
            String assignedRider = orderRow.get().getString("assigned_rider_id");
            if (assignedRider != null || !isDispatchEligibleStatus(orderStatus)) {
                tx.rollback();
                return false;
            }

            // Ensure no active non-expired PENDING offer already exists for this order
            Optional<SqlRow> activeOffer = tx.execute(SqlStatement.of("""
                    SELECT id
                    FROM dispatch_offers
                    WHERE order_id = ?
                      AND status = 'PENDING'
                    """, SqlParameter.text(orderId))).firstRow();
            if (activeOffer.isPresent()) {
                tx.rollback();
                return false;
            }

            // Compute next attempt number for analytics
            long priorAttempts = tx.execute(SqlStatement.of(
                    "SELECT COUNT(*) AS cnt FROM dispatch_offers WHERE order_id = ?",
                    SqlParameter.text(orderId)
            )).firstRow().map(r -> r.getLong("cnt")).orElse(0L);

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
                return false;
            }

            tx.execute(SqlStatement.of("""
                    INSERT INTO rider_capacity_reservations (
                        id, rider_id, order_id, status, expires_at, created_at, updated_at
                    ) VALUES (?, ?, ?, 'RESERVED', ?, ?, ?)
                    """,
                    SqlParameter.text(reservationId),
                    SqlParameter.text(riderId),
                    SqlParameter.text(orderId),
                    SqlParameter.text(expiresIso),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(nowIso)
            ));

            tx.execute(SqlStatement.of("""
                    INSERT INTO dispatch_offers (
                        id, order_id, rider_id, reservation_id, distance_km,
                        attempt_number, status, expires_at, version, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?, 0, ?)
                    """,
                    SqlParameter.text(offerId),
                    SqlParameter.text(orderId),
                    SqlParameter.text(riderId),
                    SqlParameter.text(reservationId),
                    SqlParameter.real(distanceKm),
                    SqlParameter.integer(priorAttempts + 1),
                    SqlParameter.text(expiresIso),
                    SqlParameter.text(nowIso)
            ));
            return true;
        });

        if (!created) {
            return Optional.empty();
        }
        DispatchOfferRecord record = new DispatchOfferRecord(
                offerId, orderId, riderId, reservationId, distanceKm,
                "PENDING", expiresAt, null, 0L, now
        );
        eventHub.publish(orderId, "dispatch.offer", Map.of(
                "offerId", offerId,
                "orderId", orderId,
                "riderId", riderId,
                "distanceKm", distanceKm,
                "expiresAt", expiresIso,
                "status", "PENDING"
        ));
        return Optional.of(record);
    }

    public OfferActionResult acceptOffer(String offerId, String riderId, Instant now) {
        String nowIso = now.toString();
        String assignmentId = UUID.randomUUID().toString();

        OfferActionResult result = db.inTransaction(tx -> {
            SqlResult offerLookup = tx.execute(SqlStatement.of("""
                    SELECT id, order_id, rider_id, reservation_id, distance_km,
                           status, expires_at, responded_at, version, created_at
                    FROM dispatch_offers
                    WHERE id = ?
                    """, SqlParameter.text(offerId)));
            Optional<SqlRow> rowOpt = offerLookup.firstRow();
            if (rowOpt.isEmpty()) {
                tx.rollback();
                return OfferActionResult.rejected("NOT_FOUND", "Offer not found");
            }
            DispatchOfferRecord offer = mapRow(rowOpt.get());
            if (!offer.riderId().equals(riderId)) {
                tx.rollback();
                return OfferActionResult.rejected("UNAUTHORIZED_RIDER", "Offer belongs to a different rider");
            }
            // Idempotency: if this exact rider already accepted this offer, return success cleanly
            if ("ACCEPTED".equals(offer.status())) {
                Optional<SqlRow> existingAssignment = tx.execute(SqlStatement.of("""
                        SELECT id
                        FROM order_assignments
                        WHERE order_id = ? AND rider_id = ?
                        ORDER BY assigned_at DESC
                        LIMIT 1
                        """, SqlParameter.text(offer.orderId()), SqlParameter.text(riderId))).firstRow();
                String existingOrderStatus = tx.execute(SqlStatement.of(
                        "SELECT status FROM orders WHERE id = ?",
                        SqlParameter.text(offer.orderId())
                )).firstRow().map(r -> r.getString("status")).orElse("ASSIGNED");
                return OfferActionResult.accepted(
                        offer.orderId(),
                        offerId,
                        riderId,
                        existingAssignment.map(r -> r.getString("id")).orElse(assignmentId),
                        existingOrderStatus,
                        true
                );
            }
            if ("EXPIRED".equals(offer.status())) {
                tx.rollback();
                return OfferActionResult.rejected("EXPIRED", "Offer expired after 30 seconds; late acceptance rejected");
            }
            if ("CANCELLED".equals(offer.status())) {
                tx.rollback();
                return OfferActionResult.rejected("CANCELLED", "Order or offer was cancelled");
            }
            if (!"PENDING".equals(offer.status())) {
                tx.rollback();
                return OfferActionResult.rejected("CONFLICT", "Offer is no longer pending (status: " + offer.status() + ")");
            }
            if (offer.isExpiredAt(now)) {
                tx.rollback();
                return OfferActionResult.rejected("EXPIRED", "Offer expired after 30 seconds; late acceptance rejected");
            }

            // Verify rider is still eligible (not OFFLINE/UNAVAILABLE/SUSPENDED and within capacity)
            Optional<SqlRow> riderRowOpt = tx.execute(SqlStatement.of("""
                    SELECT status, active_orders, max_capacity
                    FROM riders
                    WHERE id = ?
                    """, SqlParameter.text(riderId))).firstRow();
            if (riderRowOpt.isEmpty()) {
                tx.rollback();
                return OfferActionResult.rejected("RIDER_UNAVAILABLE", "Rider profile not found");
            }
            String riderStatus = riderRowOpt.get().getString("status");
            long activeOrders = riderRowOpt.get().getLong("active_orders");
            long maxCapacity = riderRowOpt.get().getLong("max_capacity");
            if (!"AVAILABLE".equals(riderStatus) && !"BUSY".equals(riderStatus)) {
                tx.rollback();
                return OfferActionResult.rejected("RIDER_UNAVAILABLE",
                        "Rider is currently " + riderStatus + " and cannot accept offers");
            }
            if (activeOrders > maxCapacity) {
                tx.rollback();
                return OfferActionResult.rejected("CAPACITY_EXCEEDED",
                        "Rider has exceeded maximum concurrent order capacity");
            }

            // Conditional update verifies PENDING AND expires_at > now inside the write lock
            SqlResult offerUpdate = tx.execute(SqlStatement.of("""
                    UPDATE dispatch_offers
                    SET status = 'ACCEPTED',
                        responded_at = ?,
                        version = version + 1
                    WHERE id = ?
                      AND rider_id = ?
                      AND status = 'PENDING'
                      AND expires_at > ?
                    """,
                    SqlParameter.text(nowIso),
                    SqlParameter.text(offerId),
                    SqlParameter.text(riderId),
                    SqlParameter.text(nowIso)
            ));
            if (offerUpdate.affectedRowCount() != 1L) {
                tx.rollback();
                return OfferActionResult.rejected("EXPIRED", "Offer expired or was already processed");
            }

            Optional<SqlRow> orderStatusRow = tx.execute(SqlStatement.of(
                    "SELECT status, assigned_rider_id FROM orders WHERE id = ?",
                    SqlParameter.text(offer.orderId())
            )).firstRow();
            if (orderStatusRow.isEmpty()) {
                tx.rollback();
                return OfferActionResult.rejected("NOT_FOUND", "Order not found");
            }
            String previousStatus = orderStatusRow.get().getString("status");
            if ("CANCELLED".equals(previousStatus)) {
                tx.rollback();
                return OfferActionResult.rejected("CANCELLED", "Order was cancelled before acceptance");
            }
            if (orderStatusRow.get().getString("assigned_rider_id") != null) {
                tx.rollback();
                return OfferActionResult.rejected("ALREADY_ASSIGNED", "Order is already assigned to another rider");
            }

            // Phase 2 orders stay READY (assigned_rider_id set); Phase 1 orders move to ASSIGNED
            boolean isPhase2Ready = "READY".equals(previousStatus);
            String nextOrderStatus = isPhase2Ready ? OrderStatus.READY.name() : OrderStatus.ASSIGNED.name();

            SqlResult orderUpdate = tx.execute(SqlStatement.of("""
                    UPDATE orders
                    SET status = ?,
                        assigned_rider_id = ?,
                        version = version + 1,
                        updated_at = ?
                    WHERE id = ?
                      AND status IN ('PENDING_ASSIGNMENT', 'PREPARING', 'READY_FOR_PICKUP', 'READY')
                      AND assigned_rider_id IS NULL
                    """,
                    SqlParameter.text(nextOrderStatus),
                    SqlParameter.text(riderId),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(offer.orderId())
            ));
            if (orderUpdate.affectedRowCount() != 1L) {
                tx.rollback();
                return OfferActionResult.rejected("ALREADY_ASSIGNED", "Order already assigned or cancelled");
            }

            tx.execute(SqlStatement.of("""
                    UPDATE rider_capacity_reservations
                    SET status = 'COMMITTED',
                        updated_at = ?
                    WHERE order_id = ?
                      AND rider_id = ?
                      AND status = 'RESERVED'
                    """,
                    SqlParameter.text(nowIso),
                    SqlParameter.text(offer.orderId()),
                    SqlParameter.text(riderId)
            ));

            tx.execute(SqlStatement.of("""
                    INSERT INTO order_assignments (id, order_id, rider_id, status, assigned_at)
                    VALUES (?, ?, ?, 'ASSIGNED', ?)
                    """,
                    SqlParameter.text(assignmentId),
                    SqlParameter.text(offer.orderId()),
                    SqlParameter.text(riderId),
                    SqlParameter.text(nowIso)
            ));

            tx.execute(SqlStatement.of("""
                    INSERT INTO order_status_history (
                        id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
                    ) VALUES (?, ?, ?, ?, 'RIDER', ?, 'Rider accepted 30s dispatch offer', ?)
                    """,
                    SqlParameter.text(UUID.randomUUID().toString()),
                    SqlParameter.text(offer.orderId()),
                    SqlParameter.text(previousStatus),
                    SqlParameter.text(nextOrderStatus),
                    SqlParameter.text(riderId),
                    SqlParameter.text(nowIso)
            ));

            // Record assignment completion timestamp in dispatch_events for latency metrics
            tx.execute(SqlStatement.of("""
                    UPDATE dispatch_events
                    SET status = 'ASSIGNED',
                        assigned_at = ?,
                        updated_at = ?
                    WHERE order_id = ?
                      AND status IN ('PENDING', 'PUBLISHED')
                    """,
                    SqlParameter.text(nowIso),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(offer.orderId())
            ));

            return OfferActionResult.accepted(offer.orderId(), offerId, riderId, assignmentId, nextOrderStatus, false);
        });

        if (result.accepted() && !result.idempotentReplay()) {
            eventHub.publish(result.orderId(), "order.status", Map.of(
                    "orderId", result.orderId(),
                    "status", result.orderStatus(),
                    "riderId", riderId,
                    "offerId", offerId,
                    "timestamp", nowIso
            ));
            eventHub.publishStatus(result.orderId(), result.orderStatus());
            eventHub.publishDeliveryUpdate(
                    result.orderId(),
                    "A rider has been assigned and is heading to the restaurant."
            );
        }
        return result;
    }

    public boolean rejectOffer(String offerId, String riderId, Instant now) {
        return transitionOfferAndRelease(offerId, riderId, "REJECTED", now, false);
    }

    public int expirePendingOffers(Instant now) {
        String nowIso = now.toString();
        SqlResult expiredRows = db.execute(SqlStatement.of("""
                SELECT id, order_id, rider_id
                FROM dispatch_offers
                WHERE status = 'PENDING'
                  AND expires_at <= ?
                ORDER BY expires_at ASC
                LIMIT 50
                """, SqlParameter.text(nowIso)));

        int count = 0;
        for (SqlRow row : expiredRows.rows()) {
            String offerId = row.getString("id");
            String riderId = row.getString("rider_id");
            if (transitionOfferAndRelease(offerId, riderId, "EXPIRED", now, true)) {
                count++;
            }
        }
        return count;
    }

    /**
     * Cancels any PENDING offers for an order (e.g., when the order is cancelled during dispatch)
     * and atomically releases the tentative rider capacity reservation.
     */
    public int cancelPendingOffersForOrder(String orderId, Instant now) {
        String nowIso = now.toString();
        SqlResult pendingRows = db.execute(SqlStatement.of("""
                SELECT id, rider_id
                FROM dispatch_offers
                WHERE order_id = ?
                  AND status = 'PENDING'
                """, SqlParameter.text(orderId)));

        int cancelled = 0;
        for (SqlRow row : pendingRows.rows()) {
            String offerId = row.getString("id");
            String riderId = row.getString("rider_id");
            boolean ok = db.inTransaction(tx -> {
                if (tx.execute(SqlStatement.of("""
                        UPDATE dispatch_offers
                        SET status = 'CANCELLED',
                            responded_at = ?,
                            version = version + 1
                        WHERE id = ? AND status = 'PENDING'
                        """, SqlParameter.text(nowIso), SqlParameter.text(offerId))).affectedRowCount() != 1L) {
                    tx.rollback();
                    return false;
                }
                tx.execute(SqlStatement.of("""
                        UPDATE rider_capacity_reservations
                        SET status = 'RELEASED',
                            updated_at = ?
                        WHERE order_id = ? AND rider_id = ? AND status = 'RESERVED'
                        """, SqlParameter.text(nowIso), SqlParameter.text(orderId), SqlParameter.text(riderId)));
                tx.execute(SqlStatement.of("""
                        UPDATE riders
                        SET active_orders = active_orders - 1,
                            version = version + 1,
                            updated_at = ?
                        WHERE id = ? AND active_orders > 0
                        """, SqlParameter.text(nowIso), SqlParameter.text(riderId)));
                return true;
            });
            if (ok) {
                cancelled++;
                eventHub.publish(orderId, "dispatch.offer.cancelled", Map.of(
                        "offerId", offerId,
                        "orderId", orderId,
                        "riderId", riderId,
                        "status", "CANCELLED",
                        "timestamp", nowIso
                ));
            }
        }
        return cancelled;
    }

    public Set<String> findExcludedRiderIdsForOrder(String orderId) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT DISTINCT rider_id
                FROM dispatch_offers
                WHERE order_id = ?
                  AND status IN ('REJECTED', 'EXPIRED')
                """, SqlParameter.text(orderId)));
        Set<String> excluded = new HashSet<>();
        for (SqlRow row : result.rows()) {
            excluded.add(row.getString("rider_id"));
        }
        return excluded;
    }

    public boolean hasActivePendingOffer(String orderId, Instant now) {
        return db.execute(SqlStatement.of("""
                SELECT id
                FROM dispatch_offers
                WHERE order_id = ?
                  AND status = 'PENDING'
                  AND expires_at > ?
                LIMIT 1
                """, SqlParameter.text(orderId), SqlParameter.text(now.toString()))).firstRow().isPresent();
    }

    public List<DispatchOfferRecord> findPendingForRider(String riderId, Instant now) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, order_id, rider_id, reservation_id, distance_km,
                       status, expires_at, responded_at, version, created_at
                FROM dispatch_offers
                WHERE rider_id = ?
                  AND status = 'PENDING'
                  AND expires_at > ?
                ORDER BY expires_at ASC
                """, SqlParameter.text(riderId), SqlParameter.text(now.toString())));
        return result.rows().stream().map(DispatchOfferService::mapRow).toList();
    }

    public List<DispatchOfferRecord> findAllPending(Instant now) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, order_id, rider_id, reservation_id, distance_km,
                       status, expires_at, responded_at, version, created_at
                FROM dispatch_offers
                WHERE status = 'PENDING'
                  AND expires_at > ?
                ORDER BY expires_at ASC
                LIMIT 50
                """, SqlParameter.text(now.toString())));
        return result.rows().stream().map(DispatchOfferService::mapRow).toList();
    }

    public static boolean isDispatchEligibleStatus(String status) {
        return "PENDING_ASSIGNMENT".equals(status)
                || "PREPARING".equals(status)
                || "READY_FOR_PICKUP".equals(status)
                || "READY".equals(status);
    }

    private boolean transitionOfferAndRelease(
            String offerId,
            String riderId,
            String targetStatus,
            Instant now,
            boolean checkExpired
    ) {
        String nowIso = now.toString();
        String orderId = db.inTransaction(tx -> {
            String sql = checkExpired
                    ? """
                      UPDATE dispatch_offers
                      SET status = ?, responded_at = ?, version = version + 1
                      WHERE id = ? AND rider_id = ? AND status = 'PENDING' AND expires_at <= ?
                      """
                    : """
                      UPDATE dispatch_offers
                      SET status = ?, responded_at = ?, version = version + 1
                      WHERE id = ? AND rider_id = ? AND status = 'PENDING'
                      """;
            SqlStatement stmt = checkExpired
                    ? SqlStatement.of(sql,
                            SqlParameter.text(targetStatus),
                            SqlParameter.text(nowIso),
                            SqlParameter.text(offerId),
                            SqlParameter.text(riderId),
                            SqlParameter.text(nowIso))
                    : SqlStatement.of(sql,
                            SqlParameter.text(targetStatus),
                            SqlParameter.text(nowIso),
                            SqlParameter.text(offerId),
                            SqlParameter.text(riderId));

            if (tx.execute(stmt).affectedRowCount() != 1L) {
                tx.rollback();
                return null;
            }

            Optional<SqlRow> orderRow = tx.execute(SqlStatement.of(
                    "SELECT order_id FROM dispatch_offers WHERE id = ?",
                    SqlParameter.text(offerId)
            )).firstRow();
            String oid = orderRow.map(r -> r.getString("order_id")).orElse(null);
            if (oid != null) {
                tx.execute(SqlStatement.of("""
                        UPDATE rider_capacity_reservations
                        SET status = ?, updated_at = ?
                        WHERE order_id = ? AND rider_id = ? AND status = 'RESERVED'
                        """,
                        SqlParameter.text("EXPIRED".equals(targetStatus) ? "EXPIRED" : "RELEASED"),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(oid),
                        SqlParameter.text(riderId)
                ));
            }

            tx.execute(SqlStatement.of("""
                    UPDATE riders
                    SET active_orders = active_orders - 1,
                        version = version + 1,
                        updated_at = ?
                    WHERE id = ?
                      AND active_orders > 0
                    """,
                    SqlParameter.text(nowIso),
                    SqlParameter.text(riderId)
            ));
            return oid;
        });

        if (orderId == null) {
            return false;
        }
        eventHub.publish(orderId, "dispatch.offer." + targetStatus.toLowerCase(), Map.of(
                "offerId", offerId,
                "orderId", orderId,
                "riderId", riderId,
                "status", targetStatus,
                "timestamp", nowIso
        ));
        requeueDispatch(orderId, now);
        return true;
    }

    private void requeueDispatch(String orderId, Instant now) {
        SqlResult row = db.execute(SqlStatement.of(
                "SELECT restaurant_id, status, assigned_rider_id FROM orders WHERE id = ?",
                SqlParameter.text(orderId)
        ));
        Optional<SqlRow> orderOpt = row.firstRow();
        if (orderOpt.isEmpty()) {
            return;
        }
        String status = orderOpt.get().getString("status");
        String assignedRider = orderOpt.get().getString("assigned_rider_id");
        if (assignedRider != null || !isDispatchEligibleStatus(status)) {
            return;
        }
        String restaurantId = orderOpt.get().getString("restaurant_id");
        Optional<RestaurantRecord> restOpt = restaurantRepository.findById(restaurantId);
        restOpt.ifPresent(rest -> {
            String eventId = UUID.randomUUID().toString();
            String nowIso = now.toString();
            DispatchEventPublisher.OrderDispatchEvent dispatchEvent = new DispatchEventPublisher.OrderDispatchEvent(
                    eventId,
                    orderId,
                    rest.id(),
                    rest.pickupLatitude(),
                    rest.pickupLongitude(),
                    now
            );
            String payloadJson;
            try {
                payloadJson = OUTBOX_MAPPER.writeValueAsString(dispatchEvent);
            } catch (JsonProcessingException ex) {
                throw new IllegalStateException("Failed to serialize requeued dispatch event", ex);
            }
            db.execute(SqlStatement.of("""
                    INSERT INTO dispatch_events (
                        id, order_id, event_type, payload_json, status, attempts, created_at, updated_at
                    ) VALUES (?, ?, 'ORDER_DISPATCH_REQUEUED', ?, 'PENDING', 0, ?, ?)
                    """,
                    SqlParameter.text(eventId),
                    SqlParameter.text(orderId),
                    SqlParameter.text(payloadJson),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(nowIso)
            ));
            try {
                dispatchPublisher.publishOrderDispatchRequested(dispatchEvent);
            } catch (RuntimeException ignored) {
                // Outbox relay scheduler retries PENDING dispatch_events automatically
            }
        });
    }

    private static DispatchOfferRecord mapRow(SqlRow row) {
        String responded = row.getString("responded_at");
        return new DispatchOfferRecord(
                row.getString("id"),
                row.getString("order_id"),
                row.getString("rider_id"),
                row.getString("reservation_id"),
                row.getDouble("distance_km"),
                row.getString("status"),
                Instant.parse(row.getString("expires_at")),
                responded == null ? null : Instant.parse(responded),
                row.getLong("version"),
                Instant.parse(row.getString("created_at"))
        );
    }

    public record OfferActionResult(
            boolean accepted,
            String orderId,
            String offerId,
            String riderId,
            String assignmentId,
            String orderStatus,
            boolean idempotentReplay,
            String errorCode,
            String reason
    ) {
        static OfferActionResult accepted(
                String orderId,
                String offerId,
                String riderId,
                String assignmentId,
                String orderStatus,
                boolean idempotentReplay
        ) {
            return new OfferActionResult(true, orderId, offerId, riderId, assignmentId, orderStatus, idempotentReplay, null, null);
        }

        static OfferActionResult rejected(String errorCode, String reason) {
            return new OfferActionResult(false, null, null, null, null, null, false, errorCode, reason);
        }
    }
}
