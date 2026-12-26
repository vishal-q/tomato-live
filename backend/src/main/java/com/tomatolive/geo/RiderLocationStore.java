package com.tomatolive.geo;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.geo.Point;

/**
 * Isolated abstraction for live rider GPS location storage and nearest-rider geospatial queries.
 * Implementations store high-frequency coordinates strictly outside Turso (Redis GEO by default).
 */
public interface RiderLocationStore {

    void updateLocation(String riderId, double latitude, double longitude);

    void removeLocation(String riderId);

    Optional<Point> getRiderCoordinates(String riderId);

    Optional<Instant> getLastSeen(String riderId);

    boolean isLocationFresh(String riderId, Instant cutoff);

    Set<String> findStaleRiders(Instant cutoff);

    List<RiderGeoLocationService.NearbyRider> findNearestRiders(
            double latitude,
            double longitude,
            double radiusKm,
            int limit
    );

    List<RiderGeoLocationService.NearbyRider> findNearestFreshRiders(
            double latitude,
            double longitude,
            double radiusKm,
            int limit,
            Instant freshCutoff
    );

    long countTrackedRiders();

    long countFreshRiders(Instant freshCutoff);
}
