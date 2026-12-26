package com.tomatolive.dispatch;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.DispatchOfferRecord;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.RiderRecord;
import com.tomatolive.geo.RiderGeoLocationService;
import com.tomatolive.geo.RiderLocationStore;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.RiderCapacityRepository;
import com.tomatolive.sse.OrderEventHub;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * RabbitMQ consumer that performs asynchronous nearest-rider dispatch:
 *   1. Validates order eligibility, unassigned state, payment verification (for READY orders),
 *      and absence of an active PENDING offer (idempotent under duplicate messages).
 *   2. Queries Redis GEO for nearest FRESH riders within configurable radius.
 *   3. Excludes riders who previously rejected or timed out on this order.
 *   4. Creates a 30-second dispatch offer with atomic tentative capacity reservation.
 */
@Component
public class DispatchConsumerWorker {

    private static final Logger log = LoggerFactory.getLogger(DispatchConsumerWorker.class);

    private final RiderLocationStore geoService;
    private final RiderCapacityRepository riderCapacityRepository;
    private final OrderRepository orderRepository;
    private final DispatchOfferService dispatchOfferService;
    private final SqlDatabaseClient db;
    private final OrderEventHub eventHub;
    private final double searchRadiusKm;
    private final int maxCandidates;
    private final Duration offlineThreshold;

    public DispatchConsumerWorker(
            RiderLocationStore geoService,
            RiderCapacityRepository riderCapacityRepository,
            OrderRepository orderRepository,
            DispatchOfferService dispatchOfferService,
            SqlDatabaseClient db,
            OrderEventHub eventHub,
            @Value("${tomato.dispatch.search-radius-km:10.0}") double searchRadiusKm,
            @Value("${tomato.dispatch.max-candidates:20}") int maxCandidates,
            @Value("${tomato.rider.offline-threshold-ms:60000}") long offlineThresholdMs
    ) {
        this.geoService = geoService;
        this.riderCapacityRepository = riderCapacityRepository;
        this.orderRepository = orderRepository;
        this.dispatchOfferService = dispatchOfferService;
        this.db = db;
        this.eventHub = eventHub;
        this.searchRadiusKm = Math.max(0.5, searchRadiusKm);
        this.maxCandidates = Math.max(1, maxCandidates);
        this.offlineThreshold = Duration.ofMillis(Math.max(10_000L, offlineThresholdMs));
    }

    @RabbitListener(queues = "${tomato.rabbitmq.dispatch-queue:tomato.dispatch.queue}")
    public void handleDispatchRequested(DispatchEventPublisher.OrderDispatchEvent event) {
        if (event == null || event.orderId() == null || event.orderId().isBlank()) {
            log.warn("Ignoring malformed dispatch message with missing orderId");
            return;
        }
        Instant now = Instant.now();
        OrderRecord order = orderRepository.findById(event.orderId()).orElse(null);
        if (order == null
                || order.assignedRiderId() != null
                || !DispatchOfferService.isDispatchEligibleStatus(order.status().name())) {
            markOutboxDispatched(event.eventId(), now, "PUBLISHED", null);
            return;
        }

        // Verify payment before dispatching Phase 2 READY orders
        if (order.status() == OrderStatus.READY && !isPaymentVerified(order.id())) {
            log.warn("Rejected dispatch for READY order {} due to unverified payment", order.id());
            markOutboxDispatched(event.eventId(), now, "FAILED", "UNVERIFIED_PAYMENT");
            return;
        }

        // Idempotency: if a non-expired PENDING offer already exists, ignore duplicate message
        if (dispatchOfferService.hasActivePendingOffer(order.id(), now)) {
            markOutboxDispatched(event.eventId(), now, "PUBLISHED", null);
            return;
        }

        Instant freshCutoff = now.minus(offlineThreshold);
        List<RiderGeoLocationService.NearbyRider> candidates;
        try {
            candidates = geoService.findNearestFreshRiders(
                    event.pickupLatitude(),
                    event.pickupLongitude(),
                    searchRadiusKm,
                    maxCandidates,
                    freshCutoff
            );
        } catch (RuntimeException ex) {
            log.warn("Redis GEO unavailable while dispatching order {}: {}", order.id(), ex.getMessage());
            recordTransientError(event.eventId(), now, "REDIS_UNAVAILABLE");
            return;
        }

        Set<String> excludedRiders = dispatchOfferService.findExcludedRiderIdsForOrder(order.id());

        for (RiderGeoLocationService.NearbyRider candidate : candidates) {
            if (excludedRiders.contains(candidate.riderId())) {
                continue;
            }
            RiderRecord rider = riderCapacityRepository.findById(candidate.riderId()).orElse(null);
            if (rider == null || !rider.hasAvailableCapacity()) {
                continue;
            }
            Optional<DispatchOfferRecord> offerOpt = dispatchOfferService.createOfferWithCapacityReservation(
                    order.id(),
                    rider.id(),
                    rider.version(),
                    candidate.distanceKm(),
                    now
            );
            if (offerOpt.isPresent()) {
                markOutboxDispatched(event.eventId(), now, "PUBLISHED", null);
                log.info("Issued 30s dispatch offer {} for order {} to rider {}",
                        offerOpt.get().id(), order.id(), rider.id());
                return;
            }
        }

        log.warn("No eligible fresh rider available for order {} within {} km", order.id(), searchRadiusKm);
        recordTransientError(event.eventId(), now, "NO_ELIGIBLE_RIDERS");
        eventHub.publish(order.id(), "dispatch.pending", Map.of(
                "orderId", order.id(),
                "status", order.status().name(),
                "message", "Searching for nearby available riders",
                "timestamp", now.toString()
        ));
    }

    private boolean isPaymentVerified(String orderId) {
        Optional<SqlRow> payRow = db.execute(SqlStatement.of(
                "SELECT status FROM payments WHERE order_id = ?",
                SqlParameter.text(orderId)
        )).firstRow();
        String status = payRow.map(r -> r.getString("status")).orElse("UNPAID");
        return "SUCCESS".equals(status) || "SUCCEEDED".equals(status);
    }

    private void markOutboxDispatched(String eventId, Instant now, String status, String error) {
        if (eventId == null || eventId.isBlank()) {
            return;
        }
        String nowIso = now.toString();
        db.execute(SqlStatement.of("""
                UPDATE dispatch_events
                SET status = ?,
                    attempts = attempts + 1,
                    published_at = COALESCE(published_at, ?),
                    dispatched_at = COALESCE(dispatched_at, ?),
                    last_error = ?,
                    updated_at = ?
                WHERE id = ?
                  AND status = 'PENDING'
                """,
                SqlParameter.text(status),
                SqlParameter.text(nowIso),
                SqlParameter.text(nowIso),
                SqlParameter.text(error),
                SqlParameter.text(nowIso),
                SqlParameter.text(eventId)
        ));
    }

    private void recordTransientError(String eventId, Instant now, String error) {
        if (eventId == null || eventId.isBlank()) {
            return;
        }
        db.execute(SqlStatement.of("""
                UPDATE dispatch_events
                SET last_error = ?,
                    updated_at = ?
                WHERE id = ?
                  AND status = 'PENDING'
                """,
                SqlParameter.text(error),
                SqlParameter.text(now.toString()),
                SqlParameter.text(eventId)
        ));
    }
}
