package com.tomatolive.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.OrderStatusHistoryRecord;
import com.tomatolive.domain.PaymentRecord;
import com.tomatolive.geo.RiderLocationStore;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.OrderStatusHistoryRepository;
import com.tomatolive.repository.PaymentRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Evidence-backed delay reason classifier analyzing actual Turso timestamps, payment status,
 * dispatch offer expiration history, and Redis GEO rider location freshness.
 * Never classifies a delay without supporting evidence (returns UNKNOWN otherwise).
 */
@Service
public class DelayClassificationService {

    public enum DelayCategory {
        RESTAURANT_PREPARATION_DELAY,
        RIDER_UNAVAILABLE,
        DISPATCH_DELAY,
        RIDER_LOCATION_STALE,
        TRAFFIC_OR_TRAVEL_DELAY,
        PAYMENT_DELAY,
        UNKNOWN
    }

    private final SqlDatabaseClient db;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final RiderLocationStore locationStore;
    private final ObjectMapper objectMapper;
    private final Duration staleThreshold;

    public DelayClassificationService(
            SqlDatabaseClient db,
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            OrderStatusHistoryRepository historyRepository,
            RiderLocationStore locationStore,
            ObjectMapper objectMapper,
            @Value("${tomato.rider.offline-threshold-ms:60000}") long staleThresholdMs
    ) {
        this.db = db;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.historyRepository = historyRepository;
        this.locationStore = locationStore;
        this.objectMapper = objectMapper;
        this.staleThreshold = Duration.ofMillis(Math.max(10_000L, staleThresholdMs));
    }

    public DelayClassificationResult classifyAndPersist(String orderId, Instant now) {
        OrderRecord order = orderRepository.findById(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Order not found"));
        PaymentRecord payment = paymentRepository.findByOrderId(orderId).orElse(null);
        List<OrderStatusHistoryRecord> history = historyRepository.findByOrderId(orderId);

        // Fetch dispatch offer history for this order
        SqlResult offersRes = db.execute(SqlStatement.of("""
                SELECT status, created_at, responded_at, expires_at
                FROM dispatch_offers
                WHERE order_id = ?
                ORDER BY created_at ASC
                """, SqlParameter.text(orderId)));
        long expiredOffers = offersRes.rows().stream().filter(r -> "EXPIRED".equals(r.getString("status"))).count();
        long rejectedOffers = offersRes.rows().stream().filter(r -> "REJECTED".equals(r.getString("status"))).count();

        // Check dispatch events for NO_ELIGIBLE_RIDERS / failures
        SqlResult dispatchRes = db.execute(SqlStatement.of("""
                SELECT status, last_error, created_at, assigned_at
                FROM dispatch_events
                WHERE order_id = ?
                ORDER BY created_at DESC
                """, SqlParameter.text(orderId)));
        boolean noEligibleRiders = dispatchRes.rows().stream()
                .anyMatch(r -> "NO_ELIGIBLE_RIDERS".equals(r.getString("last_error")));
        boolean dispatchFailed = dispatchRes.rows().stream()
                .anyMatch(r -> "FAILED".equals(r.getString("status")));

        Instant placedAt = order.createdAt();
        Instant acceptedAt = findTimestamp(history, OrderStatus.ACCEPTED);
        Instant readyAt = findTimestamp(history, OrderStatus.READY);
        if (readyAt == null) {
            readyAt = findTimestamp(history, OrderStatus.READY_FOR_PICKUP);
        }
        Instant pickedUpAt = findTimestamp(history, OrderStatus.PICKED_UP);
        Instant assignedAt = findTimestamp(history, OrderStatus.ASSIGNED);
        Instant paymentUpdatedAt = payment == null ? null : payment.updatedAt();
        String paymentStatus = payment == null ? "UNPAID" : payment.status().name();

        // Check rider GPS freshness safely if assigned
        Boolean riderLocationStale = null;
        Instant riderLastSeen = null;
        if (order.assignedRiderId() != null) {
            try {
                Optional<Instant> seen = locationStore.getLastSeen(order.assignedRiderId());
                if (seen.isPresent()) {
                    riderLastSeen = seen.get();
                    riderLocationStale = Duration.between(riderLastSeen, now).compareTo(staleThreshold) > 0;
                } else {
                    riderLocationStale = true;
                }
            } catch (RuntimeException ignored) {
                riderLocationStale = null; // Redis unavailable; do not assume stale
            }
        }

        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("orderStatus", order.status().name());
        evidence.put("paymentStatus", paymentStatus);
        evidence.put("placedAt", placedAt.toString());
        if (paymentUpdatedAt != null) evidence.put("paymentUpdatedAt", paymentUpdatedAt.toString());
        if (acceptedAt != null) evidence.put("acceptedAt", acceptedAt.toString());
        if (readyAt != null) evidence.put("readyAt", readyAt.toString());
        if (assignedAt != null) evidence.put("assignedAt", assignedAt.toString());
        if (pickedUpAt != null) evidence.put("pickedUpAt", pickedUpAt.toString());
        evidence.put("expiredOffers", expiredOffers);
        evidence.put("rejectedOffers", rejectedOffers);
        evidence.put("noEligibleRidersFlag", noEligibleRiders);
        if (riderLastSeen != null) evidence.put("riderLastSeen", riderLastSeen.toString());
        if (riderLocationStale != null) evidence.put("riderLocationStale", riderLocationStale);

        DelayCategory category = DelayCategory.UNKNOWN;
        double confidence = 0.25;
        String summary = "Insufficient evidence to attribute a specific delay reason.";

        // Rule 1: Payment delay / unpaid order blocking restaurant acceptance
        if ((order.status() == OrderStatus.PLACED || order.status() == OrderStatus.CREATED)
                && !"SUCCESS".equals(paymentStatus) && !"SUCCEEDED".equals(paymentStatus)) {
            long waitMin = Math.max(0, Duration.between(placedAt, now).toMinutes());
            if (waitMin >= 3 || "FAILED".equals(paymentStatus)) {
                category = DelayCategory.PAYMENT_DELAY;
                confidence = "FAILED".equals(paymentStatus) ? 0.95 : 0.85;
                summary = "FAILED".equals(paymentStatus)
                        ? "Payment attempt failed, blocking restaurant acceptance."
                        : "Order has been waiting " + waitMin + " minutes for verified payment.";
                evidence.put("minutesAwaitingPayment", waitMin);
            }
        }
        // Rule 2: Stale rider location while assigned / in transit
        else if ((order.status() == OrderStatus.ASSIGNED || order.status() == OrderStatus.PICKED_UP
                || (order.status() == OrderStatus.READY && order.assignedRiderId() != null))
                && Boolean.TRUE.equals(riderLocationStale)) {
            category = DelayCategory.RIDER_LOCATION_STALE;
            confidence = 0.88;
            summary = "Assigned rider location has not refreshed within the freshness threshold.";
        }
        // Rule 3: Rider unavailable (no eligible riders nearby or multiple expired/rejected offers)
        else if (order.assignedRiderId() == null
                && (order.status() == OrderStatus.READY || order.status() == OrderStatus.READY_FOR_PICKUP
                    || order.status() == OrderStatus.PENDING_ASSIGNMENT)
                && (noEligibleRiders || expiredOffers + rejectedOffers >= 2)) {
            category = DelayCategory.RIDER_UNAVAILABLE;
            confidence = noEligibleRiders ? 0.92 : 0.82;
            summary = noEligibleRiders
                    ? "No nearby eligible rider was available during dispatch search."
                    : "Dispatch cycled through " + (expiredOffers + rejectedOffers) + " expired/rejected offer(s) with no acceptance.";
        }
        // Rule 4: Dispatch delay (order ready > 5 min without assignment, or failed dispatch event)
        else if (order.assignedRiderId() == null && readyAt != null
                && (Duration.between(readyAt, now).toMinutes() >= 5 || dispatchFailed || expiredOffers + rejectedOffers >= 1)) {
            long waitMin = Math.max(0, Duration.between(readyAt, now).toMinutes());
            category = DelayCategory.DISPATCH_DELAY;
            confidence = dispatchFailed ? 0.90 : 0.78;
            summary = dispatchFailed
                    ? "Dispatch job recorded a failure while attempting rider assignment."
                    : "Order has been ready for " + waitMin + " minutes without an assigned rider.";
            evidence.put("minutesSinceReady", waitMin);
        }
        // Rule 5: Restaurant preparation delay (accepted > 20 min without reaching READY)
        else if (acceptedAt != null && readyAt == null && Duration.between(acceptedAt, now).toMinutes() >= 20) {
            long prepMin = Duration.between(acceptedAt, now).toMinutes();
            category = DelayCategory.RESTAURANT_PREPARATION_DELAY;
            confidence = 0.84;
            summary = "Restaurant has been preparing this order for " + prepMin + " minutes since acceptance.";
            evidence.put("minutesSinceAccepted", prepMin);
        }
        // Rule 6: Travel / transit delay (picked up > 25 min ago and not yet delivered)
        else if (order.status() == OrderStatus.PICKED_UP && pickedUpAt != null
                && Duration.between(pickedUpAt, now).toMinutes() >= 25) {
            long transitMin = Duration.between(pickedUpAt, now).toMinutes();
            category = DelayCategory.TRAFFIC_OR_TRAVEL_DELAY;
            confidence = 0.76;
            summary = "Order has been in transit for " + transitMin + " minutes since pickup (no live traffic feed connected).";
            evidence.put("minutesInTransit", transitMin);
        }

        String id = UUID.randomUUID().toString();
        String evidenceJson = toJson(evidence);
        String nowIso = now.toString();

        try {
            db.execute(SqlStatement.of("""
                    INSERT INTO order_delay_classifications (
                        id, order_id, category, confidence, evidence_json, summary, source, classified_at
                    ) VALUES (?, ?, ?, ?, ?, ?, 'DETERMINISTIC', ?)
                    """,
                    SqlParameter.text(id),
                    SqlParameter.text(orderId),
                    SqlParameter.text(category.name()),
                    SqlParameter.real(confidence),
                    SqlParameter.text(evidenceJson),
                    SqlParameter.text(summary),
                    SqlParameter.text(nowIso)
            ));
        } catch (RuntimeException ignored) {
            // Do not break customer support answers if persistence fails temporarily
        }

        return new DelayClassificationResult(
                id, orderId, category, confidence, evidence, summary, "DETERMINISTIC", now);
    }

    public List<Map<String, Object>> listRecentClassifications(int limit) {
        SqlResult res = db.execute(SqlStatement.of("""
                SELECT id, order_id, category, confidence, evidence_json, summary, source, classified_at
                FROM order_delay_classifications
                ORDER BY classified_at DESC
                LIMIT ?
                """, SqlParameter.integer(Math.max(1, Math.min(200, limit)))));
        return res.rows().stream().map(SqlRow::values).toList();
    }

    private static Instant findTimestamp(List<OrderStatusHistoryRecord> history, OrderStatus target) {
        return history.stream()
                .filter(h -> h.toStatus() == target)
                .map(OrderStatusHistoryRecord::createdAt)
                .findFirst()
                .orElse(null);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    public record DelayClassificationResult(
            String id,
            String orderId,
            DelayCategory category,
            double confidence,
            Map<String, Object> evidence,
            String summary,
            String source,
            Instant classifiedAt
    ) {}
}
