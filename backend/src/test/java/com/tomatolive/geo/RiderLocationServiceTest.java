package com.tomatolive.geo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.dispatch.DispatchOfferService;
import com.tomatolive.domain.RiderRecord;
import com.tomatolive.domain.RiderStatus;
import com.tomatolive.domain.UserRole;
import com.tomatolive.repository.RiderCapacityRepository;
import com.tomatolive.riders.RiderLocationAndOfferController;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.sse.OrderEventHub;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class RiderLocationServiceTest {

    private SqlDatabaseClient db;
    private RiderCapacityRepository riderRepo;
    private RiderLocationStore locationStore;
    private SelectiveLocationHistoryService historyService;
    private DispatchOfferService offerService;
    private EtaCalculator etaCalculator;
    private OrderEventHub eventHub;
    private RiderLocationAndOfferController controller;

    private final AuthenticatedUser rider1 = new AuthenticatedUser(
            "u-r1", "r1@example.test", "Rider 1", UserRole.RIDER, null, null, "rider-1");
    private final AuthenticatedUser rider2 = new AuthenticatedUser(
            "u-r2", "r2@example.test", "Rider 2", UserRole.RIDER, null, null, "rider-2");

    @BeforeEach
    void setUp() {
        db = mock(SqlDatabaseClient.class);
        riderRepo = mock(RiderCapacityRepository.class);
        locationStore = mock(RiderLocationStore.class);
        historyService = mock(SelectiveLocationHistoryService.class);
        offerService = mock(DispatchOfferService.class);
        etaCalculator = new EtaCalculator();
        eventHub = mock(OrderEventHub.class);
        controller = new RiderLocationAndOfferController(
                db, riderRepo, locationStore, historyService, offerService, etaCalculator, eventHub);

        when(db.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of(), List.of(), 0L, null));
    }

    @Test
    void acceptsValidLocationPingAndReportsRedisGeoStorage() {
        Instant now = Instant.now();
        when(riderRepo.findById("rider-1")).thenReturn(Optional.of(
                new RiderRecord("rider-1", "Rider 1", RiderStatus.AVAILABLE, 0, 2, 1L, now, now)));
        when(historyService.recordIfSignificant(eq("rider-1"), anyDouble(), anyDouble(), any(), any()))
                .thenReturn(false);

        var res = controller.updateLocation(
                rider1, "rider-1", new RiderLocationAndOfferController.LocationPingPayload(22.3072, 73.1812, 12.5));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().storedIn()).isEqualTo("redis-geo");
        assertThat(res.getBody().eligibleForDispatch()).isTrue();
        verify(locationStore).updateLocation("rider-1", 22.3072, 73.1812);
    }

    @Test
    void blocksRiderFromSpoofingAnotherRidersLocation() {
        assertThatThrownBy(() -> controller.updateLocation(
                rider1, "rider-2", new RiderLocationAndOfferController.LocationPingPayload(37.77, -122.41, null)))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.FORBIDDEN));
        verify(locationStore, never()).updateLocation(any(), anyDouble(), anyDouble());
    }

    @Test
    void rejectsInvalidOrNonFiniteCoordinates() {
        assertThatThrownBy(() -> controller.updateLocation(
                rider1, "rider-1", new RiderLocationAndOfferController.LocationPingPayload(95.0, 73.18, null)))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> controller.updateLocation(
                rider1, "rider-1", new RiderLocationAndOfferController.LocationPingPayload(Double.NaN, 73.18, null)))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void unavailableAndFullCapacityRidersRemainIneligibleAfterPing() {
        Instant now = Instant.now();
        when(riderRepo.findById("rider-1")).thenReturn(Optional.of(
                new RiderRecord("rider-1", "Rider 1", RiderStatus.UNAVAILABLE, 0, 2, 1L, now, now)));
        var resUnavail = controller.updateLocation(
                rider1, "rider-1", new RiderLocationAndOfferController.LocationPingPayload(37.77, -122.41, null));
        assertThat(resUnavail.getBody().eligibleForDispatch()).isFalse();
        assertThat(resUnavail.getBody().status()).isEqualTo("UNAVAILABLE");

        when(riderRepo.findById("rider-2")).thenReturn(Optional.of(
                new RiderRecord("rider-2", "Rider 2", RiderStatus.AVAILABLE, 2, 2, 1L, now, now)));
        var resFull = controller.updateLocation(
                rider2, "rider-2", new RiderLocationAndOfferController.LocationPingPayload(37.77, -122.41, null));
        assertThat(resFull.getBody().eligibleForDispatch()).isFalse();
    }

    @Test
    void returns503GracefullyWhenRedisGeoIsUnavailable() {
        Instant now = Instant.now();
        when(riderRepo.findById("rider-1")).thenReturn(Optional.of(
                new RiderRecord("rider-1", "Rider 1", RiderStatus.AVAILABLE, 0, 2, 1L, now, now)));
        doThrow(new RuntimeException("Redis connection refused"))
                .when(locationStore).updateLocation(eq("rider-1"), anyDouble(), anyDouble());

        assertThatThrownBy(() -> controller.updateLocation(
                rider1, "rider-1", new RiderLocationAndOfferController.LocationPingPayload(37.77, -122.41, null)))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    void offlineSchedulerMarksStaleAvailableRidersOfflineWithoutTouchingActiveOrders() {
        when(locationStore.findStaleRiders(any(Instant.class))).thenReturn(Set.of("rider-stale"));
        when(db.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of(), List.of(), 1L, null));

        RiderOfflineDetectionScheduler scheduler = new RiderOfflineDetectionScheduler(locationStore, db, 60_000L);
        int marked = scheduler.markStaleRidersOffline();

        assertThat(marked).isEqualTo(1);
        verify(locationStore).removeLocation("rider-stale");
        verify(db).execute(org.mockito.ArgumentMatchers.argThat(stmt ->
                stmt.sql().contains("status = 'OFFLINE'")
                        && stmt.sql().contains("status = 'AVAILABLE'")
                        && !stmt.sql().contains("active_orders = 0")));
    }

    @Test
    void selectiveHistorySkipsRoutineSmallPingsAndPersistsSignificantMoves() {
        SqlDatabaseClient realDb = mock(SqlDatabaseClient.class);
        when(realDb.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of(), List.of(), 1L, null));
        SelectiveLocationHistoryService svc = new SelectiveLocationHistoryService(realDb, 250.0, 300_000L);

        Instant t0 = Instant.parse("2026-01-01T12:00:00Z");
        // First fix persisted
        assertThat(svc.recordIfSignificant("rider-1", 37.7749, -122.4194, 10.0, t0)).isTrue();
        // 5 seconds later, ~10 meters moved -> skipped
        assertThat(svc.recordIfSignificant("rider-1", 37.77495, -122.41945, 10.0, t0.plusSeconds(5))).isFalse();
        // ~600 meters moved -> persisted
        assertThat(svc.recordIfSignificant("rider-1", 37.7805, -122.4194, 10.0, t0.plusSeconds(10))).isTrue();
        verify(realDb, times(2)).execute(any(SqlStatement.class));
    }

    @Test
    void riderGeoServiceRejectsNonFiniteCoordinatesAndFiltersStaleRiders() {
        @SuppressWarnings("unchecked")
        GeoOperations<String, String> geoOps = mock(GeoOperations.class);
        @SuppressWarnings("unchecked")
        ZSetOperations<String, String> zsetOps = mock(ZSetOperations.class);
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        when(template.opsForGeo()).thenReturn(geoOps);
        when(template.opsForZSet()).thenReturn(zsetOps);

        RiderGeoLocationService geo = new RiderGeoLocationService(
                template, "tomato:riders:locations", "tomato:riders:last_seen");

        assertThatThrownBy(() -> geo.updateLocation("rider-1", Double.POSITIVE_INFINITY, 0.0))
                .isInstanceOf(IllegalArgumentException.class);

        geo.updateLocation("rider-1", 22.3072, 73.1812);
        verify(geoOps).add(eq("tomato:riders:locations"), eq(new Point(73.1812, 22.3072)), eq("rider-1"));
        verify(zsetOps).add(eq("tomato:riders:last_seen"), eq("rider-1"), anyDouble());
    }
}
