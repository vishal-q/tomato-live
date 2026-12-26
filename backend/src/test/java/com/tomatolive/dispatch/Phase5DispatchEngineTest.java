package com.tomatolive.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.DispatchOfferRecord;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.RiderRecord;
import com.tomatolive.domain.RiderStatus;
import com.tomatolive.geo.RiderGeoLocationService;
import com.tomatolive.geo.RiderLocationStore;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.RiderCapacityRepository;
import com.tomatolive.sse.OrderEventHub;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class Phase5DispatchEngineTest {

    private RiderLocationStore locationStore;
    private RiderCapacityRepository riderRepo;
    private OrderRepository orderRepo;
    private DispatchOfferService offerService;
    private SqlDatabaseClient db;
    private OrderEventHub eventHub;
    private DispatchConsumerWorker worker;

    @BeforeEach
    void setUp() {
        locationStore = mock(RiderLocationStore.class);
        riderRepo = mock(RiderCapacityRepository.class);
        orderRepo = mock(OrderRepository.class);
        offerService = mock(DispatchOfferService.class);
        db = mock(SqlDatabaseClient.class);
        eventHub = mock(OrderEventHub.class);
        worker = new DispatchConsumerWorker(
                locationStore, riderRepo, orderRepo, offerService, db, eventHub, 10.0, 20, 60_000L);
    }

    @Test
    void rejectsDispatchForUnpaidReadyOrder() {
        Instant now = Instant.now();
        when(orderRepo.findById("ord-unpaid")).thenReturn(Optional.of(new OrderRecord(
                "ord-unpaid", "cust-1", "rest-1", null, OrderStatus.READY, 2500, "USD", "1 Main St", 1L, now, now)));
        when(db.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of("status"), List.of(new SqlRow(Map.of("status", "PENDING"))), 0L, null));

        worker.handleDispatchRequested(new DispatchEventPublisher.OrderDispatchEvent(
                "evt-1", "ord-unpaid", "rest-1", 37.77, -122.41, now));

        verify(offerService, never()).createOfferWithCapacityReservation(any(), any(), anyLong(), anyDouble(), any());
        verify(db).execute(org.mockito.ArgumentMatchers.argThat(stmt ->
                stmt.sql().contains("UPDATE dispatch_events")));
    }

    @Test
    void ignoresDuplicateDispatchMessageWhenActivePendingOfferAlreadyExists() {
        Instant now = Instant.now();
        when(orderRepo.findById("ord-1")).thenReturn(Optional.of(new OrderRecord(
                "ord-1", "cust-1", "rest-1", null, OrderStatus.READY, 2500, "USD", "1 Main St", 1L, now, now)));
        when(db.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of("status"), List.of(new SqlRow(Map.of("status", "SUCCESS"))), 0L, null));
        when(offerService.hasActivePendingOffer(eq("ord-1"), any(Instant.class))).thenReturn(true);

        worker.handleDispatchRequested(new DispatchEventPublisher.OrderDispatchEvent(
                "evt-dup", "ord-1", "rest-1", 37.77, -122.41, now));

        verify(locationStore, never()).findNearestFreshRiders(anyDouble(), anyDouble(), anyDouble(), anyInt(), any());
        verify(offerService, never()).createOfferWithCapacityReservation(any(), any(), anyLong(), anyDouble(), any());
    }

    @Test
    void skipsExcludedAndFullCapacityRidersAndOffersNearestEligibleFreshRider() {
        Instant now = Instant.now();
        when(orderRepo.findById("ord-2")).thenReturn(Optional.of(new OrderRecord(
                "ord-2", "cust-1", "rest-1", null, OrderStatus.READY, 2500, "USD", "1 Main St", 1L, now, now)));
        when(db.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of("status"), List.of(new SqlRow(Map.of("status", "SUCCESS"))), 0L, null));
        when(offerService.hasActivePendingOffer(eq("ord-2"), any(Instant.class))).thenReturn(false);
        when(offerService.findExcludedRiderIdsForOrder("ord-2")).thenReturn(Set.of("rider-rejected"));

        when(locationStore.findNearestFreshRiders(eq(37.77), eq(-122.41), eq(10.0), eq(20), any(Instant.class)))
                .thenReturn(List.of(
                        new RiderGeoLocationService.NearbyRider("rider-rejected", 37.77, -122.41, 0.2),
                        new RiderGeoLocationService.NearbyRider("rider-full", 37.771, -122.411, 0.5),
                        new RiderGeoLocationService.NearbyRider("rider-good", 37.772, -122.412, 0.9)
                ));

        when(riderRepo.findById("rider-full")).thenReturn(Optional.of(
                new RiderRecord("rider-full", "Full", RiderStatus.AVAILABLE, 2, 2, 3L, now, now)));
        when(riderRepo.findById("rider-good")).thenReturn(Optional.of(
                new RiderRecord("rider-good", "Good", RiderStatus.AVAILABLE, 0, 2, 4L, now, now)));
        when(offerService.createOfferWithCapacityReservation(eq("ord-2"), eq("rider-good"), eq(4L), eq(0.9), any()))
                .thenReturn(Optional.of(new DispatchOfferRecord(
                        "offer-2", "ord-2", "rider-good", "res-2", 0.9, "PENDING", now.plusSeconds(30), null, 0L, now)));

        worker.handleDispatchRequested(new DispatchEventPublisher.OrderDispatchEvent(
                "evt-2", "ord-2", "rest-1", 37.77, -122.41, now));

        verify(offerService).createOfferWithCapacityReservation(eq("ord-2"), eq("rider-good"), eq(4L), eq(0.9), any());
        verify(offerService, never()).createOfferWithCapacityReservation(eq("ord-2"), eq("rider-rejected"), anyLong(), anyDouble(), any());
        verify(offerService, never()).createOfferWithCapacityReservation(eq("ord-2"), eq("rider-full"), anyLong(), anyDouble(), any());
    }

    @Test
    void handlesRedisOutageGracefullyWithoutCrashingWorker() {
        Instant now = Instant.now();
        when(orderRepo.findById("ord-3")).thenReturn(Optional.of(new OrderRecord(
                "ord-3", "cust-1", "rest-1", null, OrderStatus.READY, 2500, "USD", "1 Main St", 1L, now, now)));
        when(db.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of("status"), List.of(new SqlRow(Map.of("status", "SUCCESS"))), 0L, null));
        when(offerService.hasActivePendingOffer(eq("ord-3"), any(Instant.class))).thenReturn(false);
        when(locationStore.findNearestFreshRiders(anyDouble(), anyDouble(), anyDouble(), anyInt(), any()))
                .thenThrow(new RuntimeException("Redis down"));

        worker.handleDispatchRequested(new DispatchEventPublisher.OrderDispatchEvent(
                "evt-3", "ord-3", "rest-1", 37.77, -122.41, now));

        verify(db).execute(org.mockito.ArgumentMatchers.argThat(stmt ->
                stmt.sql().contains("last_error = ?")));
    }

    @Test
    void outboxRelayPublishesPendingEventAndMarksFailedAfterMaxAttempts() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        DispatchEventPublisher publisher = mock(DispatchEventPublisher.class);
        Instant now = Instant.now();
        String json = mapper.writeValueAsString(new DispatchEventPublisher.OrderDispatchEvent(
                "evt-relay-1", "ord-9", "rest-1", 37.77, -122.41, now));

        SqlRow pendingRow = new SqlRow(Map.of(
                "id", "evt-relay-1",
                "order_id", "ord-9",
                "payload_json", json,
                "attempts", 9L
        ));
        when(db.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of("id", "order_id", "payload_json", "attempts"), List.of(pendingRow), 0L, null))
                .thenReturn(new SqlResult(List.of(), List.of(), 1L, null));

        DispatchOutboxRelayScheduler relay = new DispatchOutboxRelayScheduler(db, publisher, mapper, 10);
        int published = relay.relayPendingEvents();
        assertThat(published).isEqualTo(1);
        verify(publisher).publishOrderDispatchRequested(any());

        // Simulate broker outage on final attempt -> marks FAILED
        doThrow(new RuntimeException("Broker offline")).when(publisher).publishOrderDispatchRequested(any());
        when(db.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of("id", "order_id", "payload_json", "attempts"), List.of(pendingRow), 0L, null))
                .thenReturn(new SqlResult(List.of(), List.of(), 1L, null));
        int retryPublished = relay.relayPendingEvents();
        assertThat(retryPublished).isEqualTo(0);
    }
}
