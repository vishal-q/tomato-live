package com.tomatolive.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.db.SqlTransaction;
import com.tomatolive.domain.OrderAssignmentResult;
import com.tomatolive.repository.OrderAssignmentRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Multi-threaded concurrency race tests verifying:
 *   1. Strictly ONE rider wins when N threads race to assign the same order simultaneously.
 *   2. A rider with max_capacity = 1 can NEVER be double-booked across concurrent orders.
 */
class DispatchRaceConditionTest {

    @Test
    void onlyOneRiderWinsConcurrentAssignmentForSameOrder() throws Exception {
        InMemoryAtomicDb db = new InMemoryAtomicDb();
        db.addRider("rider-A", 2);
        db.addRider("rider-B", 2);
        db.addRider("rider-C", 2);
        db.addOrder("order-race-1");

        OrderAssignmentRepository repo = new OrderAssignmentRepository(db);
        Instant now = Instant.parse("2026-12-21T12:00:00Z");

        String[] contenders = {"rider-A", "rider-B", "rider-C"};
        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        List<Future<OrderAssignmentResult>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            String riderId = contenders[i % contenders.length];
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                OrderAssignmentResult res = repo.assignOrderAtomically("order-race-1", 0L, riderId, 0L, now);
                if (res.assigned()) {
                    winners.incrementAndGet();
                }
                return res;
            }));
        }

        ready.await();
        start.countDown();
        for (Future<OrderAssignmentResult> f : futures) {
            f.get();
        }
        pool.shutdown();

        assertThat(winners.get()).isEqualTo(1);
        assertThat(db.totalActiveRiderLoad()).isEqualTo(1);
        assertThat(db.orderAssignedRider("order-race-1")).isNotNull();
    }

    @Test
    void riderCapacityLimitPreventsOverbookingAcrossConcurrentOrders() throws Exception {
        InMemoryAtomicDb db = new InMemoryAtomicDb();
        db.addRider("rider-cap-1", 1);
        for (int i = 0; i < 8; i++) {
            db.addOrder("order-" + i);
        }

        OrderAssignmentRepository repo = new OrderAssignmentRepository(db);
        Instant now = Instant.parse("2026-12-21T12:00:00Z");

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        List<Future<OrderAssignmentResult>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            String orderId = "order-" + i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                OrderAssignmentResult res = repo.assignOrderAtomically(orderId, 0L, "rider-cap-1", 0L, now);
                if (res.assigned()) {
                    winners.incrementAndGet();
                }
                return res;
            }));
        }

        ready.await();
        start.countDown();
        for (Future<OrderAssignmentResult> f : futures) {
            f.get();
        }
        pool.shutdown();

        assertThat(winners.get()).isEqualTo(1);
        assertThat(db.totalActiveRiderLoad()).isEqualTo(1);
    }

    /**
     * Thread-safe serialized in-memory simulation of libSQL BEGIN IMMEDIATE semantics
     * used exclusively for deterministic race condition verification in unit tests.
     */
    private static final class InMemoryAtomicDb implements SqlDatabaseClient {
        private final ReentrantLock writeLock = new ReentrantLock();
        private final Map<String, RiderState> riders = new HashMap<>();
        private final Map<String, OrderState> orders = new HashMap<>();

        void addRider(String id, int maxCapacity) {
            riders.put(id, new RiderState(0, maxCapacity, 0L));
        }

        void addOrder(String id) {
            orders.put(id, new OrderState("PENDING_ASSIGNMENT", null, 0L));
        }

        int totalActiveRiderLoad() {
            return riders.values().stream().mapToInt(r -> r.activeOrders).sum();
        }

        String orderAssignedRider(String orderId) {
            return orders.get(orderId).assignedRiderId;
        }

        @Override
        public String dialectName() {
            return "libsql-test";
        }

        @Override
        public SqlResult execute(SqlStatement statement) {
            throw new UnsupportedOperationException("Not used in race tests");
        }

        @Override
        public List<SqlResult> executeTransaction(List<SqlStatement> statements) {
            throw new UnsupportedOperationException("Not used in race tests");
        }

        @Override
        public <T> T inTransaction(Function<SqlTransaction, T> work) {
            writeLock.lock();
            try {
                Map<String, RiderState> riderSnapshot = copyRiders();
                Map<String, OrderState> orderSnapshot = copyOrders();
                boolean[] rolledBack = {false};

                SqlTransaction tx = new SqlTransaction() {
                    @Override
                    public SqlResult execute(SqlStatement stmt) {
                        String sql = stmt.sql().trim();
                        if (sql.startsWith("UPDATE riders")) {
                            String riderId = textArg(stmt, 1);
                            long expectedVersion = intArg(stmt, 2);
                            RiderState r = riders.get(riderId);
                            if (r == null || r.activeOrders >= r.maxCapacity || r.version != expectedVersion) {
                                return new SqlResult(List.of(), List.of(), 0L, null);
                            }
                            r.activeOrders += 1;
                            r.version += 1;
                            return new SqlResult(List.of(), List.of(), 1L, null);
                        }
                        if (sql.startsWith("UPDATE orders")) {
                            String riderId = textArg(stmt, 0);
                            String orderId = textArg(stmt, 2);
                            long expectedVersion = intArg(stmt, 3);
                            OrderState o = orders.get(orderId);
                            if (o == null || !"PENDING_ASSIGNMENT".equals(o.status)
                                    || o.assignedRiderId != null || o.version != expectedVersion) {
                                return new SqlResult(List.of(), List.of(), 0L, null);
                            }
                            o.status = "ASSIGNED";
                            o.assignedRiderId = riderId;
                            o.version += 1;
                            return new SqlResult(List.of(), List.of(), 1L, null);
                        }
                        // INSERT into rider_capacity_reservations / order_assignments
                        return new SqlResult(List.of(), List.of(), 1L, null);
                    }

                    @Override
                    public void rollback() {
                        rolledBack[0] = true;
                        riders.clear();
                        riders.putAll(riderSnapshot);
                        orders.clear();
                        orders.putAll(orderSnapshot);
                    }
                };

                T res = work.apply(tx);
                if (rolledBack[0]) {
                    riders.clear();
                    riders.putAll(riderSnapshot);
                    orders.clear();
                    orders.putAll(orderSnapshot);
                }
                return res;
            } finally {
                writeLock.unlock();
            }
        }

        @Override
        public boolean ping() {
            return true;
        }

        private Map<String, RiderState> copyRiders() {
            Map<String, RiderState> copy = new HashMap<>();
            riders.forEach((k, v) -> copy.put(k, new RiderState(v.activeOrders, v.maxCapacity, v.version)));
            return copy;
        }

        private Map<String, OrderState> copyOrders() {
            Map<String, OrderState> copy = new HashMap<>();
            orders.forEach((k, v) -> copy.put(k, new OrderState(v.status, v.assignedRiderId, v.version)));
            return copy;
        }

        private static String textArg(SqlStatement stmt, int idx) {
            return ((SqlParameter.Text) stmt.args().get(idx)).value();
        }

        private static long intArg(SqlStatement stmt, int idx) {
            return ((SqlParameter.Int) stmt.args().get(idx)).value();
        }
    }

    private static final class RiderState {
        int activeOrders;
        final int maxCapacity;
        long version;

        RiderState(int activeOrders, int maxCapacity, long version) {
            this.activeOrders = activeOrders;
            this.maxCapacity = maxCapacity;
            this.version = version;
        }
    }

    private static final class OrderState {
        String status;
        String assignedRiderId;
        long version;

        OrderState(String status, String assignedRiderId, long version) {
            this.status = status;
            this.assignedRiderId = assignedRiderId;
            this.version = version;
        }
    }
}
