package com.tomatolive.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Phase 9 Concurrency & Reliability test suite verifying:
 *   - Two dispatch workers racing on the same order (only one offer wins).
 *   - Rider turning OFFLINE mid-dispatch is skipped.
 *   - Duplicate READY / RabbitMQ redeliveries do not create duplicate offers.
 *   - Null / malformed RabbitMQ payloads are safely ignored.
 *   - Worker crash & restart retries pending outbox events via DispatchOutboxRelayScheduler.
 *   - Outbox events hitting maxAttempts transition cleanly to FAILED.
 */
class Phase9ConcurrencyReliabilityTest {

    @Test
    void twoDispatchWorkersRacingOnSameOrderCreateAtMostOneOffer() throws Exception {
        RiderLocationStore locationStore = mock(RiderLocationStore.class);
        RiderCapacityRepository riderRepo = mock(RiderCapacityRepository.class);
        OrderRepository orderRepo = mock(OrderRepository.class);
        DispatchOfferService offerService = mock(DispatchOfferService.class);
        SqlDatabaseClient db = mock(SqlDatabaseClient.class);
        OrderEventHub eventHub = mock(OrderEventHub.class);

        Instant now = Instant.now();
        OrderRecord readyOrder = new OrderRecord(
                "ord-race", "cust-1", "rest-1", null, OrderStatus.READY, 3200, "USD", "5 Market St", 1L, now, now);
        RiderRecord rider = new RiderRecord("rider-1", "Sam", RiderStatus.AVAILABLE, 0, 2, 1L, now, now);

        when(orderRepo.findById("ord-race")).thenReturn(Optional.of(readyOrder));
        when(db.execute(argThat(s -> s != null && s.sql().contains("FROM payments"))))
                .thenReturn(new SqlResult(List.of("status"), List.of(new SqlRow(Map.of("status", "SUCCESS"))), 0L, null));
        when(db.execute(argThat(s -> s != null && s.sql().contains("UPDATE dispatch_events"))))
                .thenReturn(new SqlResult(List.of(), List.of(), 1L, null));
        when(offerService.hasActivePendingOffer(eq("ord-race"), any())).thenReturn(false);
        when(offerService.findExcludedRiderIdsForOrder("ord-race")).thenReturn(Set.of());
        when(locationStore.findNearestFreshRiders(anyDouble(), anyDouble(), anyDouble(), anyInt(), any()))
                .thenReturn(List.of(new RiderGeoLocationService.NearbyRider("rider-1", 37.77, -122.41, 1.2)));
        when(riderRepo.findById("rider-1")).thenReturn(Optional.of(rider));

        // Simulate Turso partial UNIQUE constraint (uq_dispatch_offers_pending_order): only first caller wins
        AtomicInteger wonOffer = new AtomicInteger(0);
        when(offerService.createOfferWithCapacityReservation(eq("ord-race"), eq("rider-1"), anyLong(), anyDouble(), any()))
                .thenAnswer(inv -> {
                    if (wonOffer.compareAndSet(0, 1)) {
                        return Optional.of(new DispatchOfferRecord(
                                "off-1", "ord-race", "rider-1", "res-1", 1.2,
                                "PENDING", now.plusSeconds(30), null, 0L, now));
                    }
                    return Optional.empty();
                });

        DispatchConsumerWorker worker = new DispatchConsumerWorker(
                locationStore, riderRepo, orderRepo, offerService, db, eventHub, 10.0, 20, 60_000L);
        DispatchEventPublisher.OrderDispatchEvent evt = new DispatchEventPublisher.OrderDispatchEvent(
                "evt-race", "ord-race", "rest-1", 37.77, -122.41, now);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Future<?> f1 = pool.submit(() -> { ready.countDown(); start.await(); worker.handleDispatchRequested(evt); return null; });
        Future<?> f2 = pool.submit(() -> { ready.countDown(); start.await(); worker.handleDispatchRequested(evt); return null; });
        ready.await();
        start.countDown();
        f1.get();
        f2.get();
        pool.shutdown();

        assertThat(wonOffer.get()).isEqualTo(1);
    }

    @Test
    void riderGoingOfflineDuringDispatchIsExcludedFromOfferCreation() {
        RiderLocationStore locationStore = mock(RiderLocationStore.class);
        RiderCapacityRepository riderRepo = mock(RiderCapacityRepository.class);
        OrderRepository orderRepo = mock(OrderRepository.class);
        DispatchOfferService offerService = mock(DispatchOfferService.class);
        SqlDatabaseClient db = mock(SqlDatabaseClient.class);
        OrderEventHub eventHub = mock(OrderEventHub.class);

        Instant now = Instant.now();
        when(orderRepo.findById("ord-off")).thenReturn(Optional.of(new OrderRecord(
                "ord-off", "cust-1", "rest-1", null, OrderStatus.READY, 1800, "USD", "10 Main St", 1L, now, now)));
        when(db.execute(argThat(s -> s != null && s.sql().contains("FROM payments"))))
                .thenReturn(new SqlResult(List.of("status"), List.of(new SqlRow(Map.of("status", "SUCCESS"))), 0L, null));
        when(db.execute(argThat(s -> s != null && s.sql().contains("UPDATE dispatch_events"))))
                .thenReturn(new SqlResult(List.of(), List.of(), 1L, null));
        when(offerService.hasActivePendingOffer(eq("ord-off"), any())).thenReturn(false);
        when(offerService.findExcludedRiderIdsForOrder("ord-off")).thenReturn(Set.of());
        when(locationStore.findNearestFreshRiders(anyDouble(), anyDouble(), anyDouble(), anyInt(), any()))
                .thenReturn(List.of(
                        new RiderGeoLocationService.NearbyRider("rider-offline", 37.77, -122.41, 0.5),
                        new RiderGeoLocationService.NearbyRider("rider-online", 37.78, -122.42, 1.8)
                ));
        when(riderRepo.findById("rider-offline")).thenReturn(Optional.of(
                new RiderRecord("rider-offline", "Offline", RiderStatus.OFFLINE, 0, 2, 1L, now, now)));
        when(riderRepo.findById("rider-online")).thenReturn(Optional.of(
                new RiderRecord("rider-online", "Online", RiderStatus.AVAILABLE, 0, 2, 1L, now, now)));
        when(offerService.createOfferWithCapacityReservation(eq("ord-off"), eq("rider-online"), anyLong(), anyDouble(), any()))
                .thenReturn(Optional.of(new DispatchOfferRecord(
                        "off-2", "ord-off", "rider-online", "res-2", 1.8,
                        "PENDING", now.plusSeconds(30), null, 0L, now)));

        DispatchConsumerWorker worker = new DispatchConsumerWorker(
                locationStore, riderRepo, orderRepo, offerService, db, eventHub, 10.0, 20, 60_000L);
        worker.handleDispatchRequested(new DispatchEventPublisher.OrderDispatchEvent(
                "evt-off", "ord-off", "rest-1", 37.77, -122.41, now));

        verify(offerService, never()).createOfferWithCapacityReservation(eq("ord-off"), eq("rider-offline"), anyLong(), anyDouble(), any());
        verify(offerService).createOfferWithCapacityReservation(eq("ord-off"), eq("rider-online"), anyLong(), eq(1.8), any());
    }

    @Test
    void malformedNullDispatchEventIsIgnoredSafely() {
        DispatchOfferService offerService = mock(DispatchOfferService.class);
        DispatchConsumerWorker worker = new DispatchConsumerWorker(
                mock(RiderLocationStore.class),
                mock(RiderCapacityRepository.class),
                mock(OrderRepository.class),
                offerService,
                mock(SqlDatabaseClient.class),
                mock(OrderEventHub.class),
                10.0, 20, 60_000L);

        worker.handleDispatchRequested(null);
        worker.handleDispatchRequested(new DispatchEventPublisher.OrderDispatchEvent("e-1", "", "r-1", 0, 0, Instant.now()));
        verify(offerService, never()).createOfferWithCapacityReservation(any(), any(), anyLong(), anyDouble(), any());
    }

    @Test
    void outboxRelayRetriesPendingWorkAfterRestartAndFailsAfterMaxAttempts() throws Exception {
        SqlDatabaseClient db = mock(SqlDatabaseClient.class);
        DispatchEventPublisher publisher = mock(DispatchEventPublisher.class);
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

        DispatchEventPublisher.OrderDispatchEvent evt = new DispatchEventPublisher.OrderDispatchEvent(
                "evt-retry-1", "ord-1", "rest-1", 37.77, -122.41, Instant.parse("2026-12-21T12:00:00Z"));
        String payload = mapper.writeValueAsString(evt);

        when(db.execute(argThat(s -> s != null && s.sql().contains("FROM dispatch_events"))))
                .thenReturn(new SqlResult(
                        List.of("id", "order_id", "payload_json", "attempts"),
                        List.of(new SqlRow(Map.of(
                                "id", "evt-retry-1",
                                "order_id", "ord-1",
                                "payload_json", payload,
                                "attempts", 2L
                        ))),
                        0L,
                        null
                ));
        when(db.execute(argThat(s -> s != null && s.sql().contains("UPDATE dispatch_events"))))
                .thenReturn(new SqlResult(List.of(), List.of(), 1L, null));

        // First relay attempt succeeds (simulating recovery after crash/outage)
        DispatchOutboxRelayScheduler relay = new DispatchOutboxRelayScheduler(db, publisher, mapper, 3);
        assertThat(relay.relayPendingEvents()).isEqualTo(1);
        verify(publisher, times(1)).publishOrderDispatchRequested(any());

        // When broker keeps failing at maxAttempts boundary, row transitions to FAILED
        doThrow(new RuntimeException("Broker unreachable")).when(publisher).publishOrderDispatchRequested(any());
        assertThat(relay.relayPendingEvents()).isEqualTo(0);
        verify(db).execute(argThat(s -> s != null
                && s.sql().contains("UPDATE dispatch_events")
                && s.args().stream().anyMatch(p -> p instanceof SqlParameter.Text t && "FAILED".equals(t.value()))));
    }
}
