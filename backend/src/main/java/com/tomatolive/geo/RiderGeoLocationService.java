package com.tomatolive.geo;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.Metrics;
import org.springframework.stereotype.Service;

/**
 * Stores high-frequency rider GPS locations, last-seen heartbeats (for offline detection),
 * and nearest-rider radius searches exclusively in Redis.
 * High-frequency rider GPS updates are NEVER written to Turso (libSQL).
 */
@Service
public class RiderGeoLocationService implements RiderLocationStore {

    private final StringRedisTemplate redisTemplate;
    private final String riderGeoKey;
    private final String riderHeartbeatKey;

    public RiderGeoLocationService(
            StringRedisTemplate redisTemplate,
            @Value("${tomato.redis.rider-geo-key:tomato:riders:locations}") String riderGeoKey,
            @Value("${tomato.redis.rider-heartbeat-key:tomato:riders:last_seen}") String riderHeartbeatKey
    ) {
        this.redisTemplate = redisTemplate;
        this.riderGeoKey = riderGeoKey;
        this.riderHeartbeatKey = riderHeartbeatKey;
    }

    @Override
    public void updateLocation(String riderId, double latitude, double longitude) {
        if (riderId == null || riderId.isBlank()) {
            throw new IllegalArgumentException("riderId must not be blank");
        }
        if (!Double.isFinite(latitude) || latitude < -90.0 || latitude > 90.0) {
            throw new IllegalArgumentException("latitude must be a finite number between -90 and 90");
        }
        if (!Double.isFinite(longitude) || longitude < -180.0 || longitude > 180.0) {
            throw new IllegalArgumentException("longitude must be a finite number between -180 and 180");
        }
        redisTemplate.opsForGeo().add(riderGeoKey, new Point(longitude, latitude), riderId);
        redisTemplate.opsForZSet().add(riderHeartbeatKey, riderId, (double) Instant.now().toEpochMilli());
    }

    @Override
    public void removeLocation(String riderId) {
        if (riderId == null || riderId.isBlank()) {
            return;
        }
        redisTemplate.opsForZSet().remove(riderGeoKey, riderId);
        redisTemplate.opsForZSet().remove(riderHeartbeatKey, riderId);
    }

    @Override
    public Optional<Point> getRiderCoordinates(String riderId) {
        List<Point> positions = redisTemplate.opsForGeo().position(riderGeoKey, riderId);
        if (positions == null || positions.isEmpty() || positions.getFirst() == null) {
            return Optional.empty();
        }
        return Optional.of(positions.getFirst());
    }

    @Override
    public Optional<Instant> getLastSeen(String riderId) {
        Double score = redisTemplate.opsForZSet().score(riderHeartbeatKey, riderId);
        if (score == null || !Double.isFinite(score)) {
            return Optional.empty();
        }
        return Optional.of(Instant.ofEpochMilli(score.longValue()));
    }

    @Override
    public boolean isLocationFresh(String riderId, Instant cutoff) {
        Optional<Instant> lastSeen = getLastSeen(riderId);
        return lastSeen.isPresent() && lastSeen.get().isAfter(cutoff);
    }

    @Override
    public Set<String> findStaleRiders(Instant cutoff) {
        Set<String> stale = redisTemplate.opsForZSet().rangeByScore(
                riderHeartbeatKey, 0.0, (double) cutoff.toEpochMilli());
        return stale == null ? Set.of() : stale;
    }

    @Override
    public List<NearbyRider> findNearestRiders(double latitude, double longitude, double radiusKm, int limit) {
        if (radiusKm <= 0 || limit <= 0) {
            return List.of();
        }
        Circle area = new Circle(new Point(longitude, latitude), new Distance(radiusKm, Metrics.KILOMETERS));
        RedisGeoCommands.GeoRadiusCommandArgs args = RedisGeoCommands.GeoRadiusCommandArgs
                .newGeoRadiusArgs()
                .includeDistance()
                .includeCoordinates()
                .sortAscending()
                .limit(limit);

        GeoResults<RedisGeoCommands.GeoLocation<String>> results =
                redisTemplate.opsForGeo().radius(riderGeoKey, area, args);
        if (results == null) {
            return List.of();
        }
        return results.getContent().stream()
                .map(r -> {
                    Point point = r.getContent().getPoint();
                    double distanceKm = r.getDistance() == null ? 0.0 : r.getDistance().getValue();
                    return new NearbyRider(
                            r.getContent().getName(),
                            point == null ? 0.0 : point.getY(),
                            point == null ? 0.0 : point.getX(),
                            distanceKm
                    );
                })
                .toList();
    }

    @Override
    public List<NearbyRider> findNearestFreshRiders(
            double latitude,
            double longitude,
            double radiusKm,
            int limit,
            Instant freshCutoff
    ) {
        List<NearbyRider> candidates = findNearestRiders(latitude, longitude, radiusKm, limit * 2);
        return candidates.stream()
                .filter(c -> isLocationFresh(c.riderId(), freshCutoff))
                .limit(limit)
                .toList();
    }

    @Override
    public long countTrackedRiders() {
        Long count = redisTemplate.opsForZSet().zCard(riderGeoKey);
        return count == null ? 0L : count;
    }

    @Override
    public long countFreshRiders(Instant freshCutoff) {
        Long count = redisTemplate.opsForZSet().count(
                riderHeartbeatKey, (double) freshCutoff.toEpochMilli() + 1.0, Double.POSITIVE_INFINITY);
        return count == null ? 0L : count;
    }

    public record NearbyRider(String riderId, double latitude, double longitude, double distanceKm) {}
}
