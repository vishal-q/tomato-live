package com.tomatolive.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.db.SqlTransaction;
import com.tomatolive.domain.DispatchOfferRecord;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.sse.OrderEventHub;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class DispatchOfferServiceTest {

    private final Instant base = Instant.parse("2026-12-21T12:00:00Z");

    @Test
    void createsOfferWith30SecondExpiryAndReservesRiderCapacity() {
        SqlDatabaseClient db = mock(SqlDatabaseClient.class);
        SqlTransaction tx = mock(SqlTransaction.class);
        RestaurantRepository restRepo = mock(RestaurantRepository.class);
        DispatchEventPublisher publisher = mock(DispatchEventPublisher.class);
        OrderEventHub hub = mock(OrderEventHub.class);

        when(tx.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of(), List.of(), 1L, null));
        when(db.inTransaction(any())).thenAnswer(inv -> {
            Function<SqlTransaction, ?> fn = inv.getArgument(0);
            return fn.apply(tx);
        });

        DispatchOfferService service = new DispatchOfferService(db, restRepo, publisher, hub);
        Optional<DispatchOfferRecord> created = service.createOfferWithCapacityReservation(
                "order-1", "rider-1", 0L, 1.4, base);

        assertThat(created).isPresent();
        assertThat(created.get().status()).isEqualTo("PENDING");
        assertThat(created.get().expiresAt()).isEqualTo(base.plusSeconds(30));
        verify(tx, times(3)).execute(any(SqlStatement.class));
        verify(tx, never()).rollback();
    }

    @Test
    void rejectsLateAcceptanceAfter30Seconds() {
        SqlDatabaseClient db = mock(SqlDatabaseClient.class);
        SqlTransaction tx = mock(SqlTransaction.class);
        RestaurantRepository restRepo = mock(RestaurantRepository.class);
        DispatchEventPublisher publisher = mock(DispatchEventPublisher.class);
        OrderEventHub hub = mock(OrderEventHub.class);

        SqlRow expiredOfferRow = offerRow("offer-1", "order-1", "rider-1", "PENDING", base.plusSeconds(30));
        when(tx.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of("id"), List.of(expiredOfferRow), 0L, null));
        when(db.inTransaction(any())).thenAnswer(inv -> {
            Function<SqlTransaction, ?> fn = inv.getArgument(0);
            return fn.apply(tx);
        });

        DispatchOfferService service = new DispatchOfferService(db, restRepo, publisher, hub);
        // Attempt acceptance 31 seconds after creation
        DispatchOfferService.OfferActionResult result =
                service.acceptOffer("offer-1", "rider-1", base.plusSeconds(31));

        assertThat(result.accepted()).isFalse();
        assertThat(result.reason()).contains("30 seconds");
        verify(tx, times(1)).rollback();
    }

    @Test
    void rejectsOfferAndRequeuesDispatchForNextRider() {
        SqlDatabaseClient db = mock(SqlDatabaseClient.class);
        SqlTransaction tx = mock(SqlTransaction.class);
        RestaurantRepository restRepo = mock(RestaurantRepository.class);
        DispatchEventPublisher publisher = mock(DispatchEventPublisher.class);
        OrderEventHub hub = mock(OrderEventHub.class);

        SqlRow orderIdRow = new SqlRow(Map.of("order_id", "order-1"));
        SqlRow orderLookupRow = new SqlRow(Map.of("restaurant_id", "rest-1", "status", "READY_FOR_PICKUP"));

        when(tx.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of(), List.of(), 1L, null))
                .thenReturn(new SqlResult(List.of("order_id"), List.of(orderIdRow), 0L, null))
                .thenReturn(new SqlResult(List.of(), List.of(), 1L, null))
                .thenReturn(new SqlResult(List.of(), List.of(), 1L, null));
        when(db.inTransaction(any())).thenAnswer(inv -> {
            Function<SqlTransaction, ?> fn = inv.getArgument(0);
            return fn.apply(tx);
        });
        when(db.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of("restaurant_id", "status"), List.of(orderLookupRow), 0L, null));
        when(restRepo.findById("rest-1")).thenReturn(Optional.of(new RestaurantRecord(
                "rest-1", "Tomato Kitchen", "Italian", "1 Market St", true, 37.79, -122.39, base, base)));

        DispatchOfferService service = new DispatchOfferService(db, restRepo, publisher, hub);
        boolean rejected = service.rejectOffer("offer-1", "rider-1", base.plusSeconds(5));

        assertThat(rejected).isTrue();
        verify(publisher, times(1)).publishOrderDispatchRequested(any());
        verify(hub, times(1)).publish(org.mockito.ArgumentMatchers.eq("order-1"),
                org.mockito.ArgumentMatchers.eq("dispatch.offer.rejected"), any());
    }

    private static SqlRow offerRow(String id, String orderId, String riderId, String status, Instant expiresAt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("order_id", orderId);
        m.put("rider_id", riderId);
        m.put("reservation_id", "res-1");
        m.put("distance_km", 1.2);
        m.put("status", status);
        m.put("expires_at", expiresAt.toString());
        m.put("responded_at", null);
        m.put("version", 0L);
        m.put("created_at", expiresAt.minusSeconds(30).toString());
        return new SqlRow(m);
    }
}
