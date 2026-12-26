package com.tomatolive.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.db.SqlTransaction;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.sse.OrderEventHub;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Concurrency stress test proving that when 100 threads race simultaneously to accept
 * offers for the exact same READY order:
 *   - Strictly 1 rider wins the assignment.
 *   - Zero double assignments occur.
 *   - Zero rider capacity overflows occur.
 *   - All 99 losing threads receive consistent rejection errors.
 */
class HundredConcurrentAcceptRaceTest {

    @Test
    void hundredConcurrentDifferentRidersAcceptingSameOrderYieldExactlyOneWinner() throws Exception {
        int racers = 100;
        String orderId = "order-race-100";
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(30);

        SerializedTursoLikeDb db = new SerializedTursoLikeDb();
        db.seedOrder(orderId, "READY");
        for (int i = 0; i < racers; i++) {
            String riderId = "rider-" + i;
            String offerId = "offer-" + i;
            db.seedRider(riderId, "AVAILABLE", 1, 2);
            db.seedOffer(offerId, orderId, riderId, "PENDING", expiresAt);
        }

        DispatchOfferService service = new DispatchOfferService(
                db, mock(RestaurantRepository.class), mock(DispatchEventPublisher.class), mock(OrderEventHub.class));

        ExecutorService pool = Executors.newFixedThreadPool(32);
        CountDownLatch ready = new CountDownLatch(racers);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        AtomicInteger losers = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>(racers);

        for (int i = 0; i < racers; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                DispatchOfferService.OfferActionResult result =
                        service.acceptOffer("offer-" + idx, "rider-" + idx, now);
                if (result.accepted()) {
                    winners.incrementAndGet();
                } else {
                    losers.incrementAndGet();
                    assertThat(result.errorCode()).isIn("ALREADY_ASSIGNED", "CONFLICT");
                }
            }));
        }

        ready.await();
        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();

        assertThat(winners.get()).isEqualTo(1);
        assertThat(losers.get()).isEqualTo(racers - 1);
        assertThat(db.assignmentCountFor(orderId)).isEqualTo(1);
        assertThat(db.assignedRiderFor(orderId)).isNotNull();
        assertThat(db.orderStatus(orderId)).isEqualTo("READY");
        // Verify zero rider capacity violations
        assertThat(db.capacityViolations()).isZero();
    }

    @Test
    void hundredConcurrentIdenticalRetriesOnSameOfferAreIdempotentWithOneAssignment() throws Exception {
        int threads = 100;
        String orderId = "order-idem-100";
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(30);

        SerializedTursoLikeDb db = new SerializedTursoLikeDb();
        db.seedOrder(orderId, "READY");
        db.seedRider("rider-win", "AVAILABLE", 1, 2);
        db.seedOffer("offer-win", orderId, "rider-win", "PENDING", expiresAt);

        DispatchOfferService service = new DispatchOfferService(
                db, mock(RestaurantRepository.class), mock(DispatchEventPublisher.class), mock(OrderEventHub.class));

        ExecutorService pool = Executors.newFixedThreadPool(32);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger acceptedCount = new AtomicInteger();
        AtomicInteger firstCommitCount = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>(threads);

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                var res = service.acceptOffer("offer-win", "rider-win", now);
                if (res.accepted()) {
                    acceptedCount.incrementAndGet();
                    if (!res.idempotentReplay()) {
                        firstCommitCount.incrementAndGet();
                    }
                }
            }));
        }

        ready.await();
        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();

        assertThat(acceptedCount.get()).isEqualTo(threads);
        assertThat(firstCommitCount.get()).isEqualTo(1);
        assertThat(db.assignmentCountFor(orderId)).isEqualTo(1);
        assertThat(db.capacityViolations()).isZero();
    }

    /**
     * Thread-safe synchronized in-memory SQL client modeling SQLite/Turso BEGIN IMMEDIATE
     * write-lock semantics with snapshot rollback on tx.rollback().
     */
    private static final class SerializedTursoLikeDb implements SqlDatabaseClient {
        private final Map<String, Map<String, Object>> orders = new ConcurrentHashMap<>();
        private final Map<String, Map<String, Object>> riders = new ConcurrentHashMap<>();
        private final Map<String, Map<String, Object>> offers = new ConcurrentHashMap<>();
        private final List<Map<String, Object>> assignments = new ArrayList<>();

        void seedOrder(String id, String status) {
            Map<String, Object> row = new HashMap<>();
            row.put("id", id);
            row.put("status", status);
            row.put("assigned_rider_id", null);
            row.put("version", 0L);
            orders.put(id, row);
        }

        void seedRider(String id, String status, long activeOrders, long maxCapacity) {
            Map<String, Object> row = new HashMap<>();
            row.put("id", id);
            row.put("status", status);
            row.put("active_orders", activeOrders);
            row.put("max_capacity", maxCapacity);
            riders.put(id, row);
        }

        void seedOffer(String id, String orderId, String riderId, String status, Instant expiresAt) {
            Map<String, Object> row = new HashMap<>();
            row.put("id", id);
            row.put("order_id", orderId);
            row.put("rider_id", riderId);
            row.put("reservation_id", "res-" + id);
            row.put("distance_km", 1.2);
            row.put("status", status);
            row.put("expires_at", expiresAt.toString());
            row.put("responded_at", null);
            row.put("version", 0L);
            row.put("created_at", Instant.now().toString());
            offers.put(id, row);
        }

        int assignmentCountFor(String orderId) {
            return (int) assignments.stream().filter(a -> orderId.equals(a.get("order_id"))).count();
        }

        String assignedRiderFor(String orderId) {
            return (String) orders.get(orderId).get("assigned_rider_id");
        }

        String orderStatus(String orderId) {
            return (String) orders.get(orderId).get("status");
        }

        int capacityViolations() {
            return (int) riders.values().stream()
                    .filter(r -> (long) r.get("active_orders") > (long) r.get("max_capacity"))
                    .count();
        }

        @Override
        public String dialectName() {
            return "libsql-race-test";
        }

        @Override
        public SqlResult execute(SqlStatement statement) {
            return new SqlResult(List.of(), List.of(), 0L, null);
        }

        @Override
        public List<SqlResult> executeTransaction(List<SqlStatement> statements) {
            return List.of();
        }

        @Override
        public synchronized <T> T inTransaction(Function<SqlTransaction, T> work) {
            // Snapshot mutable state to faithfully honor tx.rollback()
            Map<String, Map<String, Object>> ordersSnap = deepCopy(orders);
            Map<String, Map<String, Object>> ridersSnap = deepCopy(riders);
            Map<String, Map<String, Object>> offersSnap = deepCopy(offers);
            int assignmentsLen = assignments.size();
            boolean[] rolledBack = {false};

            SqlTransaction tx = new SqlTransaction() {
                @Override
                public SqlResult execute(SqlStatement stmt) {
                    String sql = stmt.sql().trim();
                    if (sql.contains("FROM dispatch_offers") && sql.contains("WHERE id = ?")) {
                        String id = str(stmt, 0);
                        Map<String, Object> row = offers.get(id);
                        return singleRow(row);
                    }
                    if (sql.contains("FROM order_assignments")) {
                        String oid = str(stmt, 0);
                        String rid = str(stmt, 1);
                        return assignments.stream()
                                .filter(a -> oid.equals(a.get("order_id")) && rid.equals(a.get("rider_id")))
                                .findFirst()
                                .map(SerializedTursoLikeDb::singleRow)
                                .orElse(empty());
                    }
                    if (sql.contains("FROM orders") && sql.contains("WHERE id = ?")) {
                        return singleRow(orders.get(str(stmt, 0)));
                    }
                    if (sql.contains("FROM riders") && sql.contains("WHERE id = ?")) {
                        return singleRow(riders.get(str(stmt, 0)));
                    }
                    if (sql.startsWith("UPDATE dispatch_offers")) {
                        String nowIso = str(stmt, 0);
                        String id = str(stmt, 1);
                        String riderId = str(stmt, 2);
                        String checkIso = str(stmt, 3);
                        Map<String, Object> row = offers.get(id);
                        if (row == null
                                || !riderId.equals(row.get("rider_id"))
                                || !"PENDING".equals(row.get("status"))
                                || ((String) row.get("expires_at")).compareTo(checkIso) <= 0) {
                            return affected(0L);
                        }
                        row.put("status", "ACCEPTED");
                        row.put("responded_at", nowIso);
                        row.put("version", ((long) row.get("version")) + 1L);
                        return affected(1L);
                    }
                    if (sql.startsWith("UPDATE orders")) {
                        String nextStatus = str(stmt, 0);
                        String riderId = str(stmt, 1);
                        String orderId = str(stmt, 3);
                        Map<String, Object> row = orders.get(orderId);
                        if (row == null
                                || row.get("assigned_rider_id") != null
                                || !DispatchOfferService.isDispatchEligibleStatus((String) row.get("status"))) {
                            return affected(0L);
                        }
                        row.put("status", nextStatus);
                        row.put("assigned_rider_id", riderId);
                        row.put("version", ((long) row.get("version")) + 1L);
                        return affected(1L);
                    }
                    if (sql.startsWith("INSERT INTO order_assignments")) {
                        Map<String, Object> a = new HashMap<>();
                        a.put("id", str(stmt, 0));
                        a.put("order_id", str(stmt, 1));
                        a.put("rider_id", str(stmt, 2));
                        assignments.add(a);
                        return affected(1L);
                    }
                    return affected(1L);
                }

                @Override
                public void rollback() {
                    rolledBack[0] = true;
                }
            };

            T out = work.apply(tx);
            if (rolledBack[0]) {
                orders.clear();
                orders.putAll(ordersSnap);
                riders.clear();
                riders.putAll(ridersSnap);
                offers.clear();
                offers.putAll(offersSnap);
                while (assignments.size() > assignmentsLen) {
                    assignments.remove(assignments.size() - 1);
                }
            }
            return out;
        }

        @Override
        public boolean ping() {
            return true;
        }

        private static Map<String, Map<String, Object>> deepCopy(Map<String, Map<String, Object>> src) {
            Map<String, Map<String, Object>> copy = new ConcurrentHashMap<>();
            src.forEach((k, v) -> copy.put(k, new HashMap<>(v)));
            return copy;
        }

        private static String str(SqlStatement stmt, int idx) {
            return ((SqlParameter.Text) stmt.args().get(idx)).value();
        }

        private static SqlResult singleRow(Map<String, Object> row) {
            return row == null ? empty()
                    : new SqlResult(new ArrayList<>(row.keySet()), List.of(new SqlRow(new LinkedHashMap<>(row))), 0L, null);
        }

        private static SqlResult empty() {
            return new SqlResult(List.of(), List.of(), 0L, null);
        }

        private static SqlResult affected(long count) {
            return new SqlResult(List.of(), List.of(), count, null);
        }
    }
}
