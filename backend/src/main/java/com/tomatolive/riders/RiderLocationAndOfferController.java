package com.tomatolive.riders;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.dispatch.DispatchOfferService;
import com.tomatolive.domain.DispatchOfferRecord;
import com.tomatolive.domain.RiderRecord;
import com.tomatolive.domain.RiderStatus;
import com.tomatolive.domain.UserRole;
import com.tomatolive.geo.EtaCalculator;
import com.tomatolive.geo.EtaEngineService;
import com.tomatolive.geo.RiderLocationStore;
import com.tomatolive.geo.SelectiveLocationHistoryService;
import com.tomatolive.repository.RiderCapacityRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.sse.OrderEventHub;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Phase 4 + Phase 5 exact REST contract controller for rider GPS location ingestion,
 * availability management, and 30-second dispatch offer acceptance/rejection.
 *
 * All endpoints strictly enforce rider ownership (or ADMIN override) so a rider can never
 * spoof another rider's GPS coordinates or accept another rider's offer.
 */
@RestController
@RequestMapping("/api/riders")
public class RiderLocationAndOfferController {

    private final SqlDatabaseClient db;
    private final RiderCapacityRepository riderCapacityRepository;
    private final RiderLocationStore locationStore;
    private final SelectiveLocationHistoryService historyService;
    private final DispatchOfferService dispatchOfferService;
    private final EtaCalculator etaCalculator;
    private final EtaEngineService etaEngineService;
    private final OrderEventHub eventHub;
    private final ConcurrentHashMap<String, EtaEngineService.EtaResult> lastEtaByOrder = new ConcurrentHashMap<>();

    @Autowired
    public RiderLocationAndOfferController(
            SqlDatabaseClient db,
            RiderCapacityRepository riderCapacityRepository,
            RiderLocationStore locationStore,
            SelectiveLocationHistoryService historyService,
            DispatchOfferService dispatchOfferService,
            EtaCalculator etaCalculator,
            EtaEngineService etaEngineService,
            OrderEventHub eventHub
    ) {
        this.db = db;
        this.riderCapacityRepository = riderCapacityRepository;
        this.locationStore = locationStore;
        this.historyService = historyService;
        this.dispatchOfferService = dispatchOfferService;
        this.etaCalculator = etaCalculator;
        this.etaEngineService = etaEngineService;
        this.eventHub = eventHub;
    }

    // Preserved constructor overload for Phase 4 tests
    public RiderLocationAndOfferController(
            SqlDatabaseClient db,
            RiderCapacityRepository riderCapacityRepository,
            RiderLocationStore locationStore,
            SelectiveLocationHistoryService historyService,
            DispatchOfferService dispatchOfferService,
            EtaCalculator etaCalculator,
            OrderEventHub eventHub
    ) {
        this(db, riderCapacityRepository, locationStore, historyService,
                dispatchOfferService, etaCalculator, null, eventHub);
    }

    @PostMapping("/{id}/location")
    public ResponseEntity<LocationUpdateResponse> updateLocation(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable("id") String riderId,
            @Valid @RequestBody LocationPingPayload request
    ) {
        enforceRiderOwnership(user, riderId);

        double lat = request.lat();
        double lng = request.lng();
        if (!Double.isFinite(lat) || lat < -90.0 || lat > 90.0
                || !Double.isFinite(lng) || lng < -180.0 || lng > 180.0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Coordinates must be finite with lat in [-90, 90] and lng in [-180, 180]");
        }

        RiderRecord rider = riderCapacityRepository.findById(riderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rider not found"));

        Instant now = Instant.now();
        // High-frequency GPS writes go strictly to Redis GEO + last-seen ZSET
        try {
            locationStore.updateLocation(riderId, lat, lng);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Location store (Redis GEO) is temporarily unavailable");
        }

        // Selective history only (significant distance delta or periodic interval)
        boolean historyRecorded = historyService.recordIfSignificant(
                riderId, lat, lng, request.accuracyMeters(), now);

        // Broadcast live coordinates & ETA over SSE for active orders assigned to this rider
        List<SqlRow> activeOrders = db.execute(SqlStatement.of("""
                SELECT o.id AS order_id, o.status AS order_status,
                       o.delivery_latitude, o.delivery_longitude,
                       r.pickup_latitude, r.pickup_longitude
                FROM orders o
                JOIN restaurants r ON r.id = o.restaurant_id
                WHERE o.assigned_rider_id = ?
                  AND o.status IN ('READY', 'ASSIGNED', 'PICKED_UP')
                """, SqlParameter.text(riderId))).rows();

        for (SqlRow row : activeOrders) {
            String orderId = row.getString("order_id");
            String orderStatus = row.getString("order_status");
            double pickupLat = row.getDouble("pickup_latitude");
            double pickupLng = row.getDouble("pickup_longitude");
            Double targetLat = ("PICKED_UP".equals(orderStatus) && !row.isNull("delivery_latitude"))
                    ? row.getDouble("delivery_latitude")
                    : pickupLat;
            Double targetLng = ("PICKED_UP".equals(orderStatus) && !row.isNull("delivery_longitude"))
                    ? row.getDouble("delivery_longitude")
                    : pickupLng;

            // Phase 6 exact SSE location event
            eventHub.publishLocation(orderId, lat, lng, now);

            // Stabilized Phase 6 ETA event (avoids excessive oscillation)
            if (etaEngineService != null) {
                if (lastEtaByOrder.size() > 1000) {
                    Instant cutoff = now.minusSeconds(7200);
                    lastEtaByOrder.entrySet().removeIf(e ->
                            e.getValue().calculatedAt() == null || e.getValue().calculatedAt().isBefore(cutoff));
                }
                EtaEngineService.EtaResult nextEta = etaEngineService.calculate(lat, lng, targetLat, targetLng, now, now);
                Optional<EtaEngineService.EtaResult> prevEta = Optional.ofNullable(lastEtaByOrder.get(orderId));
                if (nextEta.available() && nextEta.minutes() != null && nextEta.distanceKm() != null
                        && etaEngineService.shouldBroadcast(prevEta, nextEta)) {
                    lastEtaByOrder.put(orderId, nextEta);
                    eventHub.publishEta(orderId, nextEta.minutes(), nextEta.distanceKm(), nextEta.distanceType());
                }
            }

            // Legacy Phase 1 rider.location event preserved for backwards compatibility
            var est = etaCalculator.estimate(lat, lng, pickupLat, pickupLng, true);
            eventHub.publish(orderId, "rider.location", Map.of(
                    "riderId", riderId,
                    "lat", lat,
                    "lng", lng,
                    "latitude", lat,
                    "longitude", lng,
                    "distanceKm", est.distanceKm(),
                    "etaMinutes", est.etaMinutes(),
                    "timestamp", now.toString()
            ));
        }

        // IMPORTANT: Never auto-promote UNAVAILABLE, SUSPENDED, BUSY, or full-capacity riders.
        // Only reflect their authoritative DB status & eligibility.
        boolean eligibleForDispatch = rider.hasAvailableCapacity();
        return ResponseEntity.ok(new LocationUpdateResponse(
                riderId,
                lat,
                lng,
                request.accuracyMeters(),
                rider.status().name(),
                eligibleForDispatch,
                "redis-geo",
                historyRecorded,
                activeOrders.size(),
                now
        ));
    }

    @PostMapping("/{id}/availability")
    public RiderRecord updateAvailability(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable("id") String riderId,
            @Valid @RequestBody AvailabilityRequest request
    ) {
        enforceRiderOwnership(user, riderId);
        RiderRecord existing = riderCapacityRepository.findById(riderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rider not found"));

        if (request.status() == RiderStatus.SUSPENDED && user.role() != UserRole.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only admins can suspend a rider");
        }
        if (existing.status() == RiderStatus.SUSPENDED && user.role() != UserRole.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Suspended riders cannot change availability");
        }

        Instant now = Instant.now();
        db.execute(SqlStatement.of("""
                UPDATE riders
                SET status = ?,
                    version = version + 1,
                    updated_at = ?
                WHERE id = ?
                """,
                SqlParameter.text(request.status().name()),
                SqlParameter.text(now.toString()),
                SqlParameter.text(riderId)
        ));

        if (request.status() == RiderStatus.OFFLINE || request.status() == RiderStatus.UNAVAILABLE) {
            try {
                locationStore.removeLocation(riderId);
            } catch (RuntimeException ignored) {
                // Redis outage should not prevent toggling offline status in Turso
            }
        }
        return riderCapacityRepository.findById(riderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rider not found"));
    }

    @GetMapping("/{id}/offers")
    public RiderOffersEnvelope getOffers(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable("id") String riderId
    ) {
        enforceRiderOwnership(user, riderId);
        List<DispatchOfferRecord> pending = dispatchOfferService.findPendingForRider(riderId, Instant.now());
        List<RiderOfferItem> items = pending.stream()
                .map(o -> new RiderOfferItem(
                        o.id(),
                        o.orderId(),
                        o.riderId(),
                        o.distanceKm(),
                        o.status(),
                        o.expiresAt(),
                        o.createdAt()
                ))
                .toList();
        return new RiderOffersEnvelope(items);
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    public ResponseEntity<AcceptOfferResponse> acceptOffer(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable("id") String riderId,
            @PathVariable("offerId") String offerId
    ) {
        enforceRiderOwnership(user, riderId);
        DispatchOfferService.OfferActionResult result =
                dispatchOfferService.acceptOffer(offerId, riderId, Instant.now());
        if (!result.accepted()) {
            HttpStatus status = switch (result.errorCode() == null ? "CONFLICT" : result.errorCode()) {
                case "NOT_FOUND" -> HttpStatus.NOT_FOUND;
                case "UNAUTHORIZED_RIDER" -> HttpStatus.FORBIDDEN;
                default -> HttpStatus.CONFLICT;
            };
            throw new ResponseStatusException(status, result.reason());
        }
        return ResponseEntity.ok(new AcceptOfferResponse(
                true,
                result.offerId(),
                result.orderId(),
                result.riderId(),
                result.assignmentId(),
                result.orderStatus(),
                result.idempotentReplay()
        ));
    }

    @PostMapping("/{id}/offers/{offerId}/reject")
    public ResponseEntity<Map<String, Object>> rejectOffer(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable("id") String riderId,
            @PathVariable("offerId") String offerId
    ) {
        enforceRiderOwnership(user, riderId);
        boolean rejected = dispatchOfferService.rejectOffer(offerId, riderId, Instant.now());
        if (!rejected) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Offer cannot be rejected (already processed, expired, or belongs to another rider)");
        }
        return ResponseEntity.ok(Map.of(
                "rejected", true,
                "offer_id", offerId,
                "rider_id", riderId,
                "status", "REJECTED"
        ));
    }

    private void enforceRiderOwnership(AuthenticatedUser user, String targetRiderId) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        if (user.role() == UserRole.ADMIN) {
            return;
        }
        if (user.role() != UserRole.RIDER || user.riderId() == null || user.riderId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Rider account required");
        }
        if (!user.riderId().equals(targetRiderId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Riders are not allowed to access or spoof another rider's location or offers");
        }
    }

    public record LocationPingPayload(
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lng,
            Double accuracyMeters
    ) {}

    public record LocationUpdateResponse(
            @JsonProperty("rider_id") String riderId,
            double lat,
            double lng,
            @JsonProperty("accuracy_meters") Double accuracyMeters,
            String status,
            @JsonProperty("eligible_for_dispatch") boolean eligibleForDispatch,
            @JsonProperty("stored_in") String storedIn,
            @JsonProperty("history_recorded") boolean historyRecorded,
            @JsonProperty("broadcast_orders") int broadcastOrders,
            Instant timestamp
    ) {}

    public record AvailabilityRequest(@NotNull RiderStatus status) {}

    public record RiderOffersEnvelope(List<RiderOfferItem> offers) {}

    public record RiderOfferItem(
            @JsonProperty("offer_id") String offerId,
            @JsonProperty("order_id") String orderId,
            @JsonProperty("rider_id") String riderId,
            @JsonProperty("distance_km") double distanceKm,
            String status,
            @JsonProperty("expires_at") Instant expiresAt,
            @JsonProperty("created_at") Instant createdAt
    ) {}

    public record AcceptOfferResponse(
            boolean accepted,
            @JsonProperty("offer_id") String offerId,
            @JsonProperty("order_id") String orderId,
            @JsonProperty("rider_id") String riderId,
            @JsonProperty("assignment_id") String assignmentId,
            @JsonProperty("order_status") String orderStatus,
            @JsonProperty("idempotent_replay") boolean idempotentReplay
    ) {}
}
