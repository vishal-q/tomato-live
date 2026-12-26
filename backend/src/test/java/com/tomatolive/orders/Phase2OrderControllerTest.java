
package com.tomatolive.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.db.SqlTransaction;
import com.tomatolive.domain.IdempotencyRecord;
import com.tomatolive.domain.MenuItemRecord;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.OrderStatusHistoryRecord;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.domain.UserRole;
import com.tomatolive.repository.IdempotencyRepository;
import com.tomatolive.repository.OrderStatusHistoryRepository;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.sse.OrderEventHub;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

class Phase2OrderControllerTest {

    private InMemoryPhase2Db db;
    private RestaurantRepository restaurantRepository;
    private IdempotencyRepository idempotencyRepository;
    private OrderStatusHistoryRepository historyRepository;
    private OrderEventHub eventHub;
    private ObjectMapper objectMapper;
    private Phase2OrderController controller;

    private final AuthenticatedUser customer1 = new AuthenticatedUser(
            "u-cust-1", "c1@example.test", "Cust 1",
            UserRole.CUSTOMER, "cust-1", null, null);

    private final AuthenticatedUser customer2 = new AuthenticatedUser(
            "u-cust-2", "c2@example.test", "Cust 2",
            UserRole.CUSTOMER, "cust-2", null, null);

    private final AuthenticatedUser restaurant1 = new AuthenticatedUser(
            "u-rest-1", "r1@example.test", "Kitchen 1",
            UserRole.RESTAURANT, null, "rest-1", null);

    private final AuthenticatedUser rider1 = new AuthenticatedUser(
            "u-rider-1", "d1@example.test", "Rider 1",
            UserRole.RIDER, null, null, "rider-1");

    @BeforeEach
    void setUp() {
        db = new InMemoryPhase2Db();
        restaurantRepository = mock(RestaurantRepository.class);
        idempotencyRepository = mock(IdempotencyRepository.class);
        historyRepository = mock(OrderStatusHistoryRepository.class);
        eventHub = mock(OrderEventHub.class);
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

        Instant now = Instant.now();

        when(restaurantRepository.findById("rest-1"))
                .thenReturn(Optional.of(new RestaurantRecord(
                        "rest-1",
                        "Tomato Kitchen",
                        "Italian",
                        "1 Market St",
                        true,
                        37.79,
                        -122.39,
                        now,
                        now
                )));

        when(restaurantRepository.findMenuItemsByIds(eq("rest-1"), anyList()))
                .thenReturn(List.of(
                        new MenuItemRecord(
                                "item-1",
                                "rest-1",
                                "Margherita Pizza",
                                "Mains",
                                "Classic",
                                1200L,
                                "USD",
                                true,
                                true,
                                now,
                                now
                        )
                ));

        when(historyRepository.findByOrderId(any(String.class)))
                .thenAnswer(inv -> db.historyFor(inv.getArgument(0)));

        // Wire in-memory atomic idempotency store
        when(idempotencyRepository.tryClaim(any(), any(), any(), any(), any()))
                .thenAnswer(inv -> db.tryClaimIdem(
                        inv.getArgument(0),
                        inv.getArgument(1),
                        inv.getArgument(2)
                ));

        when(idempotencyRepository.findByKey(any()))
                .thenAnswer(inv -> db.findIdem(inv.getArgument(0)));

        when(idempotencyRepository.markCompleted(
                any(), any(Integer.class), any(), any()))
                .thenAnswer(inv -> db.completeIdem(
                        inv.getArgument(0),
                        inv.getArgument(1),
                        inv.getArgument(2)
                ));

        when(idempotencyRepository.markFailed(any(), any()))
                .thenAnswer(inv -> db.failIdem(inv.getArgument(0)));

        controller = new Phase2OrderController(
                db,
                restaurantRepository,
                idempotencyRepository,
                historyRepository,
                eventHub,
                objectMapper,
                399L
        );
    }

    @Test
    void createsOrderWithRequiredFieldsAndServerCalculatedDeliveryFee()
            throws Exception {

        var req = new Phase2OrderController.CreatePhase2OrderRequest(
                "rest-1",
                "100 Main St",
                List.of(new Phase2OrderController.OrderItemInput("item-1", 2))
        );

        ResponseEntity<?> res = controller.createOrder(
                customer1, "idem-create-1", req);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        String body = (String) res.getBody();
        var json = objectMapper.readTree(body);

        assertThat(json.get("id").asText()).startsWith("order-");
        assertThat(json.get("status").asText()).isEqualTo("PLACED");
        assertThat(json.get("subtotal").asLong()).isEqualTo(2400L);
        assertThat(json.get("deliveryFee").asLong()).isEqualTo(399L);
        assertThat(json.get("total").asLong()).isEqualTo(2799L);
        assertThat(db.orderCount()).isEqualTo(1);
    }

    @Test
    void returnsOriginalResponseForDuplicateIdempotencyKeyAndRejectsConflict() {

        var req = new Phase2OrderController.CreatePhase2OrderRequest(
                "rest-1",
                "100 Main St",
                List.of(new Phase2OrderController.OrderItemInput("item-1", 1))
        );

        var conflicting = new Phase2OrderController.CreatePhase2OrderRequest(
                "rest-1",
                "999 Other St",
                List.of(new Phase2OrderController.OrderItemInput("item-1", 3))
        );

        ResponseEntity<?> first = controller.createOrder(
                customer1, "idem-dup-1", req);

        ResponseEntity<?> second = controller.createOrder(
                customer1, "idem-dup-1", req);

        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(db.orderCount()).isEqualTo(1);

        assertThatThrownBy(() ->
                controller.createOrder(customer1, "idem-dup-1", conflicting))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(
                        ((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
    }

    @Test
    void rejectsInvalidItemQuantityViaBeanValidation() {

        Validator validator =
                Validation.buildDefaultValidatorFactory().getValidator();

        var invalid = new Phase2OrderController.CreatePhase2OrderRequest(
                "rest-1",
                "100 Main St",
                List.of(new Phase2OrderController.OrderItemInput("item-1", 0))
        );

        Set<ConstraintViolation<
                Phase2OrderController.CreatePhase2OrderRequest>> violations =
                validator.validate(invalid);

        assertThat(violations).isNotEmpty();
    }

    @Test
    void enforcesRoleOwnershipStateMachineAndRecordsStatusHistory()
            throws Exception {

        var req = new Phase2OrderController.CreatePhase2OrderRequest(
                "rest-1",
                "100 Main St",
                List.of(new Phase2OrderController.OrderItemInput("item-1", 1))
        );

        ResponseEntity<?> created = controller.createOrder(
                customer1, "idem-flow-1", req);

        String orderId = objectMapper.readTree(
                (String) created.getBody()).get("id").asText();

        // Another customer cannot view private order details
        assertThatThrownBy(() -> controller.getOrder(customer2, orderId))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(
                        ((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.FORBIDDEN));

        // Customer cannot move order to ACCEPTED
        assertThatThrownBy(() -> controller.updateOrderStatus(
                customer1,
                orderId,
                new Phase2OrderController.UpdateOrderStatusRequest(
                        OrderStatus.ACCEPTED, "hack")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(
                        ((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.FORBIDDEN));

        // Illegal skip PLACED -> DELIVERED rejected with 409
        assertThatThrownBy(() -> controller.updateOrderStatus(
                restaurant1,
                orderId,
                new Phase2OrderController.UpdateOrderStatusRequest(
                        OrderStatus.DELIVERED, "skip")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(
                        ((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT));

        // Unpaid order cannot be accepted by restaurant
        assertThatThrownBy(() -> controller.updateOrderStatus(
                restaurant1,
                orderId,
                new Phase2OrderController.UpdateOrderStatusRequest(
                        OrderStatus.ACCEPTED, "Unpaid")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(
                        ((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.PAYMENT_REQUIRED));

        // Once payment succeeds, legal sequence works
        db.seedPaymentStatus(orderId, "SUCCESS");

        assertThat(controller.updateOrderStatus(
                restaurant1,
                orderId,
                new Phase2OrderController.UpdateOrderStatusRequest(
                        OrderStatus.ACCEPTED, "Accepted")).status())
                .isEqualTo(OrderStatus.ACCEPTED);

        assertThat(controller.updateOrderStatus(
                restaurant1,
                orderId,
                new Phase2OrderController.UpdateOrderStatusRequest(
                        OrderStatus.READY, "Packed")).status())
                .isEqualTo(OrderStatus.READY);

        assertThat(controller.updateOrderStatus(
                rider1,
                orderId,
                new Phase2OrderController.UpdateOrderStatusRequest(
                        OrderStatus.PICKED_UP, "Picked up")).status())
                .isEqualTo(OrderStatus.PICKED_UP);

        assertThat(controller.updateOrderStatus(
                rider1,
                orderId,
                new Phase2OrderController.UpdateOrderStatusRequest(
                        OrderStatus.DELIVERED, "Delivered")).status())
                .isEqualTo(OrderStatus.DELIVERED);

        assertThat(db.historyFor(orderId)).hasSize(5);
    }

    @Test
    void concurrentDuplicateRequestsCreateExactlyOneOrder()
            throws Exception {

        var req = new Phase2OrderController.CreatePhase2OrderRequest(
                "rest-1",
                "100 Main St",
                List.of(new Phase2OrderController.OrderItemInput("item-1", 1))
        );

        int threads = 8;

        ExecutorService pool = Executors.newFixedThreadPool(threads);

        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);

        AtomicInteger createdCount = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();

                try {
                    ResponseEntity<?> res = controller.createOrder(
                            customer1, "idem-race-key", req);

                    if (res.getStatusCode() == HttpStatus.CREATED) {
                        createdCount.incrementAndGet();
                    }

                } catch (ResponseStatusException expectedConflict) {
                    assertThat(expectedConflict.getStatusCode())
                            .isEqualTo(HttpStatus.CONFLICT);
                }

                return null;
            }));
        }

        ready.await();
        start.countDown();

        for (Future<?> future : futures) {
            future.get();
        }

        pool.shutdown();

        assertThat(createdCount.get()).isGreaterThanOrEqualTo(1);
        assertThat(db.orderCount()).isEqualTo(1);
    }

    private static final class InMemoryPhase2Db
            implements SqlDatabaseClient {

        private final Map<String, Map<String, Object>> orders =
                new ConcurrentHashMap<>();

        private final Map<String, String> paymentStatuses =
                new ConcurrentHashMap<>();

        private final Map<String, List<OrderStatusHistoryRecord>> history =
                new ConcurrentHashMap<>();

        private final Map<String, IdempotencyRecord> idem =
                new ConcurrentHashMap<>();

        void seedPaymentStatus(String orderId, String status) {
            paymentStatuses.put(orderId, status);
        }

        int orderCount() {
            return orders.size();
        }

        List<OrderStatusHistoryRecord> historyFor(String orderId) {
            return history.getOrDefault(orderId, List.of());
        }

        boolean tryClaimIdem(String key, String scope, String hash) {
            Instant now = Instant.now();

            return idem.putIfAbsent(
                    key,
                    new IdempotencyRecord(
                            key,
                            scope,
                            hash,
                            "IN_PROGRESS",
                            null,
                            null,
                            now,
                            now,
                            now.plusSeconds(3600)
                    )
            ) == null;
        }

        Optional<IdempotencyRecord> findIdem(String key) {
            return Optional.ofNullable(idem.get(key));
        }

        boolean completeIdem(String key, int code, String body) {
            IdempotencyRecord cur = idem.get(key);

            if (cur == null || !"IN_PROGRESS".equals(cur.status())) {
                return false;
            }

            idem.put(
                    key,
                    new IdempotencyRecord(
                            cur.idempotencyKey(),
                            cur.requestScope(),
                            cur.requestHash(),
                            "COMPLETED",
                            code,
                            body,
                            cur.createdAt(),
                            Instant.now(),
                            cur.expiresAt()
                    )
            );

            return true;
        }

        boolean failIdem(String key) {
            IdempotencyRecord cur = idem.get(key);

            if (cur == null || !"IN_PROGRESS".equals(cur.status())) {
                return false;
            }

            idem.put(
                    key,
                    new IdempotencyRecord(
                            cur.idempotencyKey(),
                            cur.requestScope(),
                            cur.requestHash(),
                            "FAILED",
                            null,
                            null,
                            cur.createdAt(),
                            Instant.now(),
                            cur.expiresAt()
                    )
            );

            return true;
        }

        @Override
        public String dialectName() {
            return "libsql-test";
        }

        @Override
        public synchronized SqlResult execute(SqlStatement statement) {
            String sql = statement.sql().trim();

            if (sql.contains("FROM orders") && sql.contains("WHERE id = ?")) {
                String id = ((SqlParameter.Text) statement.args().get(0)).value();
                Map<String, Object> row = orders.get(id);

                return row == null
                        ? new SqlResult(List.of(), List.of(), 0L, null)
                        : new SqlResult(
                        new ArrayList<>(row.keySet()),
                        List.of(new SqlRow(new LinkedHashMap<>(row))),
                        0L,
                        null
                );
            }

            if (sql.contains("FROM order_items")) {
                return new SqlResult(List.of(), List.of(), 0L, null);
            }

            return new SqlResult(List.of(), List.of(), 0L, null);
        }

        @Override
        public List<SqlResult> executeTransaction(
                List<SqlStatement> statements) {
            return List.of();
        }

        @Override
        public synchronized <T> T inTransaction(
                Function<SqlTransaction, T> work) {

            SqlTransaction tx = new SqlTransaction() {

                @Override
                public SqlResult execute(SqlStatement stmt) {
                    String sql = stmt.sql().trim();

                    if (sql.contains("FROM payments")
                            && sql.contains("WHERE order_id = ?")) {

                        String oid = text(stmt, 0);
                        String st = paymentStatuses.get(oid);

                        return st == null
                                ? new SqlResult(List.of(), List.of(), 0L, null)
                                : new SqlResult(
                                List.of("status"),
                                List.of(new SqlRow(Map.of("status", st))),
                                0L,
                                null
                        );
                    }

                    if (sql.startsWith("INSERT INTO orders")) {
                        String id = text(stmt, 0);

                        Map<String, Object> row = new HashMap<>();

                        row.put("id", id);
                        row.put("customer_id", text(stmt, 1));
                        row.put("restaurant_id", text(stmt, 2));
                        row.put("assigned_rider_id", null);
                        row.put("status", "PLACED");
                        row.put("subtotal_cents", num(stmt, 3));
                        row.put("delivery_fee_cents", num(stmt, 4));
                        row.put("total_cents", num(stmt, 5));
                        row.put("currency", text(stmt, 6));
                        row.put("delivery_address", text(stmt, 7));
                        row.put("version", 0L);
                        row.put("created_at", text(stmt, 8));
                        row.put("updated_at", text(stmt, 9));

                        orders.put(id, row);

                        return new SqlResult(List.of(), List.of(), 1L, null);
                    }

                    if (sql.startsWith("UPDATE orders")) {
                        boolean claiming = sql.contains("assigned_rider_id = ?");

                        String newStatus = text(stmt, 0);
                        String riderId = claiming ? text(stmt, 1) : null;
                        String updatedAt = claiming
                                ? text(stmt, 2)
                                : text(stmt, 1);

                        String orderId = claiming
                                ? text(stmt, 3)
                                : text(stmt, 2);

                        String expectedStatus = claiming
                                ? text(stmt, 4)
                                : text(stmt, 3);

                        long expectedVersion = claiming
                                ? num(stmt, 5)
                                : num(stmt, 4);

                        Map<String, Object> row = orders.get(orderId);

                        if (row == null
                                || !expectedStatus.equals(row.get("status"))
                                || expectedVersion != (long) row.get("version")) {
                            return new SqlResult(List.of(), List.of(), 0L, null);
                        }

                        row.put("status", newStatus);

                        if (claiming) {
                            row.put("assigned_rider_id", riderId);
                        }

                        row.put("version", expectedVersion + 1);
                        row.put("updated_at", updatedAt);

                        return new SqlResult(List.of(), List.of(), 1L, null);
                    }

                    if (sql.startsWith("INSERT INTO order_status_history")) {
                        boolean initial = sql.contains("NULL, 'PLACED'");

                        String id = text(stmt, 0);
                        String orderId = text(stmt, 1);

                        String from = initial ? null : text(stmt, 2);

                        OrderStatus to = initial
                                ? OrderStatus.PLACED
                                : OrderStatus.valueOf(text(stmt, 3));

                        String role = initial ? text(stmt, 2) : text(stmt, 4);
                        String actorId = initial ? text(stmt, 3) : text(stmt, 5);

                        String note = initial
                                ? "Order placed by customer"
                                : text(stmt, 6);

                        Instant ts = Instant.parse(
                                initial ? text(stmt, 4) : text(stmt, 7)
                        );

                        history.computeIfAbsent(orderId, k -> new ArrayList<>())
                                .add(new OrderStatusHistoryRecord(
                                        id,
                                        orderId,
                                        from,
                                        to,
                                        role,
                                        actorId,
                                        note,
                                        ts
                                ));

                        return new SqlResult(List.of(), List.of(), 1L, null);
                    }

                    return new SqlResult(List.of(), List.of(), 1L, null);
                }

                @Override
                public void rollback() {
                }
            };

            return work.apply(tx);
        }

        @Override
        public boolean ping() {
            return true;
        }

        private static String text(SqlStatement stmt, int idx) {
            return ((SqlParameter.Text) stmt.args().get(idx)).value();
        }

        private static long num(SqlStatement stmt, int idx) {
            return ((SqlParameter.Int) stmt.args().get(idx)).value();
        }
    }
}
