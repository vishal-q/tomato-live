package com.tomatolive.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.PaymentRecord;
import com.tomatolive.domain.PaymentStatus;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.domain.RiderRecord;
import com.tomatolive.domain.RiderStatus;
import com.tomatolive.domain.UserRole;
import com.tomatolive.geo.EtaEngineService;
import com.tomatolive.geo.HaversineEtaEngineService;
import com.tomatolive.geo.RiderLocationStore;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.OrderStatusHistoryRepository;
import com.tomatolive.repository.PaymentRepository;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.repository.RiderCapacityRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.sse.OrderEventHub;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.geo.Point;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class Phase6TrackingAndEtaTest {

    private SqlDatabaseClient db;
    private OrderRepository orderRepository;
    private RestaurantRepository restaurantRepository;
    private PaymentRepository paymentRepository;
    private OrderStatusHistoryRepository historyRepository;
    private RiderCapacityRepository riderCapacityRepository;
    private RiderLocationStore locationStore;
    private HaversineEtaEngineService etaEngine;
    private OrderEventHub eventHub;
    private OrderTrackingController controller;

    private final Instant now = Instant.parse("2026-12-21T12:00:00Z");

    @BeforeEach
    void setUp() {
        db = mock(SqlDatabaseClient.class);
        orderRepository = mock(OrderRepository.class);
        restaurantRepository = mock(RestaurantRepository.class);
        paymentRepository = mock(PaymentRepository.class);
        historyRepository = mock(OrderStatusHistoryRepository.class);
        riderCapacityRepository = mock(RiderCapacityRepository.class);
        locationStore = mock(RiderLocationStore.class);
        etaEngine = new HaversineEtaEngineService(24.0, 1.25, 60_000L, 0.08);
        eventHub = new OrderEventHub();
        controller = new OrderTrackingController(
                db, orderRepository, restaurantRepository, paymentRepository,
                historyRepository, riderCapacityRepository, locationStore,
                etaEngine, eventHub, 60_000L);
    }

    @Test
    void haversineDistanceAndEtaAreAccurateAndExplicitlyNonTraffic() {
        // ~1.11 km north along same longitude
        EtaEngineService.EtaResult result = etaEngine.calculate(
                37.7700, -122.4194,
                37.7800, -122.4194,
                now.minusSeconds(10),
                now
        );

        assertThat(result.available()).isTrue();
        assertThat(result.distanceKm()).isBetween(1.05, 1.18);
        assertThat(result.minutes()).isEqualTo(4); // (1.11 / 24 * 60) * 1.25 ~= 3.47 -> ceil 4
        assertThat(result.distanceType()).isEqualTo("STRAIGHT_LINE_HAVERSINE");
        assertThat(result.trafficDataIncluded()).isFalse();
        assertThat(result.staleLocation()).isFalse();
    }

    @Test
    void etaUnavailableWhenCoordinatesMissingOrStale() {
        EtaEngineService.EtaResult missingRider = etaEngine.calculate(null, null, 37.78, -122.41, now, now);
        assertThat(missingRider.available()).isFalse();
        assertThat(missingRider.minutes()).isNull();

        EtaEngineService.EtaResult missingTarget = etaEngine.calculate(37.77, -122.41, null, null, now, now);
        assertThat(missingTarget.available()).isFalse();

        EtaEngineService.EtaResult stale = etaEngine.calculate(
                37.77, -122.41, 37.78, -122.41, now.minusSeconds(120), now);
        assertThat(stale.available()).isFalse();
        assertThat(stale.staleLocation()).isTrue();
    }

    @Test
    void etaBroadcastHysteresisSuppressesTinyJitterAndEmitsMeaningfulChanges() {
        EtaEngineService.EtaResult first = etaEngine.calculate(37.7700, -122.4194, 37.7800, -122.4194, now, now);
        EtaEngineService.EtaResult tinyMove = etaEngine.calculate(37.7702, -122.4194, 37.7800, -122.4194, now, now);
        EtaEngineService.EtaResult bigMove = etaEngine.calculate(37.7720, -122.4194, 37.7800, -122.4194, now, now);

        assertThat(etaEngine.shouldBroadcast(Optional.empty(), first)).isTrue();
        assertThat(etaEngine.shouldBroadcast(Optional.of(first), tinyMove)).isFalse();
        assertThat(etaEngine.shouldBroadcast(Optional.of(first), bigMove)).isTrue();
    }

    @Test
    void trackStreamRejectsUnauthenticatedAndCrossCustomerRequests() {
        when(orderRepository.findById("ord-1")).thenReturn(Optional.of(sampleOrder("ord-1", "cust-1", "rider-1", OrderStatus.ASSIGNED)));
        AuthenticatedUser otherCustomer = new AuthenticatedUser("u-2", "b@x.com", "B", UserRole.CUSTOMER, "cust-2", null, null);

        assertThatThrownBy(() -> controller.trackOrderStream(null, "ord-1"))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        assertThatThrownBy(() -> controller.trackOrderStream(otherCustomer, "ord-1"))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void trackStreamAllowsOwnerAndEmitsInitialEvents() {
        OrderEventHub hubMock = mock(OrderEventHub.class);
        SseEmitter emitter = new SseEmitter(10_000L);
        when(hubMock.subscribe("ord-1")).thenReturn(emitter);

        OrderTrackingController ctrl = new OrderTrackingController(
                db, orderRepository, restaurantRepository, paymentRepository,
                historyRepository, riderCapacityRepository, locationStore,
                etaEngine, hubMock, 60_000L);

        when(orderRepository.findById("ord-1")).thenReturn(Optional.of(sampleOrder("ord-1", "cust-1", "rider-1", OrderStatus.ASSIGNED)));
        when(restaurantRepository.findById("rest-1")).thenReturn(Optional.of(sampleRestaurant()));
        when(paymentRepository.findByOrderId("ord-1")).thenReturn(Optional.of(samplePayment("ord-1", PaymentStatus.SUCCESS)));
        when(historyRepository.findByOrderId("ord-1")).thenReturn(List.of());
        when(riderCapacityRepository.findById("rider-1")).thenReturn(Optional.of(sampleRider("rider-1", RiderStatus.BUSY)));
        when(db.execute(any(SqlStatement.class))).thenReturn(new SqlResult(List.of(), List.of(), 0L, null));
        when(locationStore.getRiderCoordinates("rider-1")).thenReturn(Optional.of(new Point(-122.4194, 37.7700)));
        when(locationStore.getLastSeen("rider-1")).thenReturn(Optional.of(Instant.now()));

        AuthenticatedUser owner = new AuthenticatedUser("u-1", "a@x.com", "A", UserRole.CUSTOMER, "cust-1", null, null);
        SseEmitter returned = ctrl.trackOrderStream(owner, "ord-1");

        assertThat(returned).isSameAs(emitter);
        verify(hubMock).sendDirect(eq("ord-1"), eq(emitter), eq("status"), any());
        verify(hubMock).sendDirect(eq("ord-1"), eq(emitter), eq("location"), any());
        verify(hubMock).sendDirect(eq("ord-1"), eq(emitter), eq("eta"), any());
        verify(hubMock).sendDirect(eq("ord-1"), eq(emitter), eq("delivery_update"), any());
    }

    @Test
    void trackingSnapshotHandlesMissingCoordinatesAndRedisOutageSafely() {
        when(orderRepository.findById("ord-1")).thenReturn(Optional.of(sampleOrder("ord-1", "cust-1", "rider-1", OrderStatus.PICKED_UP)));
        when(restaurantRepository.findById("rest-1")).thenReturn(Optional.of(sampleRestaurant()));
        when(paymentRepository.findByOrderId("ord-1")).thenReturn(Optional.of(samplePayment("ord-1", PaymentStatus.SUCCESS)));
        when(historyRepository.findByOrderId("ord-1")).thenReturn(List.of());
        when(riderCapacityRepository.findById("rider-1")).thenReturn(Optional.of(sampleRider("rider-1", RiderStatus.BUSY)));
        when(db.execute(any(SqlStatement.class))).thenReturn(new SqlResult(List.of(), List.of(), 0L, null));
        when(locationStore.getRiderCoordinates("rider-1")).thenThrow(new RuntimeException("Redis down"));

        AuthenticatedUser owner = new AuthenticatedUser("u-1", "a@x.com", "A", UserRole.CUSTOMER, "cust-1", null, null);
        OrderTrackingController.TrackingSnapshot snap = controller.getTrackingSnapshot(owner, "ord-1");

        assertThat(snap.redisAvailable()).isFalse();
        assertThat(snap.deliveryLocation()).isNull();
        assertThat(snap.eta().available()).isFalse();
        assertThat(snap.eta().reason()).containsIgnoringCase("Redis");
    }

    @Test
    void trackingSnapshotFlagsOfflineAndStaleRider() {
        when(orderRepository.findById("ord-1")).thenReturn(Optional.of(sampleOrder("ord-1", "cust-1", "rider-1", OrderStatus.ASSIGNED)));
        when(restaurantRepository.findById("rest-1")).thenReturn(Optional.of(sampleRestaurant()));
        when(paymentRepository.findByOrderId("ord-1")).thenReturn(Optional.of(samplePayment("ord-1", PaymentStatus.SUCCESS)));
        when(historyRepository.findByOrderId("ord-1")).thenReturn(List.of());
        when(riderCapacityRepository.findById("rider-1")).thenReturn(Optional.of(sampleRider("rider-1", RiderStatus.OFFLINE)));
        when(db.execute(any(SqlStatement.class))).thenReturn(new SqlResult(List.of(), List.of(), 0L, null));
        when(locationStore.getRiderCoordinates("rider-1")).thenReturn(Optional.of(new Point(-122.4194, 37.7700)));
        when(locationStore.getLastSeen("rider-1")).thenReturn(Optional.of(Instant.now().minusSeconds(300)));

        AuthenticatedUser owner = new AuthenticatedUser("u-1", "a@x.com", "A", UserRole.CUSTOMER, "cust-1", null, null);
        OrderTrackingController.TrackingSnapshot snap = controller.getTrackingSnapshot(owner, "ord-1");

        assertThat(snap.riderOffline()).isTrue();
        assertThat(snap.riderLocation()).isNotNull();
        assertThat(snap.riderLocation().stale()).isTrue();
        assertThat(snap.eta().available()).isFalse();
        assertThat(snap.eta().staleLocation()).isTrue();
    }

    @Test
    void orderEventHubSupportsMultipleSubscribersSendsHeartbeatsAndCleansUpDeadEmitters() {
        SseEmitter e1 = eventHub.subscribe("ord-multi");
        SseEmitter e2 = eventHub.subscribe("ord-multi");
        assertThat(eventHub.activeSubscribers("ord-multi")).isEqualTo(2);
        assertThat(eventHub.totalActiveSubscribers()).isEqualTo(2);

        int sent = eventHub.sendHeartbeats();
        assertThat(sent).isEqualTo(2);

        // Complete first emitter and verify hub removes it via callback
        e1.complete();
        assertThat(eventHub.activeSubscribers("ord-multi")).isEqualTo(1);
        assertThat(e2).isNotNull();
    }

    private OrderRecord sampleOrder(String id, String customerId, String riderId, OrderStatus status) {
        return new OrderRecord(id, customerId, "rest-1", riderId, status, 2500, "USD", "10 Market St", 1L, now, now);
    }

    private RestaurantRecord sampleRestaurant() {
        return new RestaurantRecord("rest-1", "Roma Kitchen", "Italian", "1 Main St", true, 37.7800, -122.4194, now, now);
    }

    private PaymentRecord samplePayment(String orderId, PaymentStatus status) {
        return new PaymentRecord("pay-1", orderId, "mock_ref", "evt-1", 2500, "USD", status, now, now);
    }

    private RiderRecord sampleRider(String id, RiderStatus status) {
        return new RiderRecord(id, "Alex", status, 1, 2, 1L, now, now);
    }
}
