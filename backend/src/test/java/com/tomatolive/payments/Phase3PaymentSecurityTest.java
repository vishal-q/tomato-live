package com.tomatolive.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.db.SqlTransaction;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.PaymentStatus;
import com.tomatolive.domain.UserRole;
import com.tomatolive.orders.Phase2OrderController;
import com.tomatolive.repository.IdempotencyRepository;
import com.tomatolive.repository.OrderStatusHistoryRepository;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.sse.OrderEventHub;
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
import org.springframework.web.server.ResponseStatusException;

class Phase3PaymentSecurityTest {

    // Test-only signing secret matching .env.example convention (never used in production)
    private static final String TEST_SECRET = "whsec_test_phase3_unit_verification_only";

    private InMemoryPaymentDb db;
    private WebhookSignatureVerifier verifier;
    private Phase3PaymentService paymentService;
    private Phase2OrderController orderController;
    private Instant now;

    private final AuthenticatedUser restaurantUser = new AuthenticatedUser(
            "u-rest-1", "r@example.test", "Kitchen", UserRole.RESTAURANT, null, "rest-1", null);

    @BeforeEach
    void setUp() {
        db = new InMemoryPaymentDb();
        db.seedOrder("order-123", "cust-1", "rest-1", 500L, "USD", "PLACED");
        verifier = new WebhookSignatureVerifier(TEST_SECRET, 300L);
        OrderEventHub hub = mock(OrderEventHub.class);
        ObjectMapper mapper = new ObjectMapper();
        paymentService = new Phase3PaymentService(db, verifier, mapper, hub);
        orderController = new Phase2OrderController(
                db,
                mock(RestaurantRepository.class),
                mock(IdempotencyRepository.class),
                mock(OrderStatusHistoryRepository.class),
                hub,
                mapper,
                399L
        );
        now = Instant.parse("2026-12-21T20:00:00Z");
    }

    @Test
    void processesValidTimestampedWebhookAndUnlocksRestaurantAcceptance() {
        String raw = "{\"id\":\"payment-event-101\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"order-123\",\"amount\":500}}";
        String sig = verifier.buildTimestampedHeader(now.getEpochSecond(), raw);

        Phase3PaymentService.WebhookOutcome outcome = paymentService.processWebhook(raw, sig, now);
        assertThat(outcome.received()).isTrue();
        assertThat(outcome.paymentStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(db.paymentStatus("order-123")).isEqualTo("SUCCESS");

        // Restaurant can now accept the paid order
        var updated = orderController.updateOrderStatus(
                restaurantUser, "order-123", new Phase2OrderController.UpdateOrderStatusRequest(OrderStatus.ACCEPTED, "Paid"));
        assertThat(updated.status()).isEqualTo(OrderStatus.ACCEPTED);
    }

    @Test
    void rejectsInvalidAndForgedSignaturesAndExpiredTimestamp() {
        String raw = "{\"id\":\"evt-bad\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"order-123\",\"amount\":500}}";
        long t = now.getEpochSecond();

        // Invalid signature
        assertThatThrownBy(() -> paymentService.processWebhook(raw, "t=" + t + ",v1=" + "a".repeat(64), now))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));

        // Forged signature with wrong secret
        WebhookSignatureVerifier attacker = new WebhookSignatureVerifier("whsec_attacker_wrong_secret", 300L);
        String forged = attacker.buildTimestampedHeader(t, raw);
        assertThatThrownBy(() -> paymentService.processWebhook(raw, forged, now))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));

        // Expired timestamp (10 minutes old > 5 min tolerance)
        String expired = verifier.buildTimestampedHeader(t - 600L, raw);
        assertThatThrownBy(() -> paymentService.processWebhook(raw, expired, now))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));

        assertThat(db.webhookEventCount()).isZero();
    }

    @Test
    void preservesExactRawBodyWhitespaceDuringVerification() {
        String prettyRaw = "{\n  \"id\": \"evt-ws-1\",\n  \"type\": \"payment.succeeded\",\n  \"data\": { \"order_id\": \"order-123\", \"amount\": 500 }\n}";
        String compact = "{\"id\":\"evt-ws-1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"order-123\",\"amount\":500}}";
        String sigForPretty = verifier.buildTimestampedHeader(now.getEpochSecond(), prettyRaw);

        // Sending compact body with signature computed over pretty body MUST fail
        assertThatThrownBy(() -> paymentService.processWebhook(compact, sigForPretty, now))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));

        // Sending exact pretty body MUST succeed
        assertThat(paymentService.processWebhook(prettyRaw, sigForPretty, now).paymentStatus())
                .isEqualTo(PaymentStatus.SUCCESS);
    }

    @Test
    void rejectsDuplicateReplayedWrongAmountUnknownOrderAndUnsupportedType() {
        String validRaw = "{\"id\":\"evt-dup-1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"order-123\",\"amount\":500}}";
        String validSig = verifier.buildTimestampedHeader(now.getEpochSecond(), validRaw);
        paymentService.processWebhook(validRaw, validSig, now);

        // Duplicate / replayed event
        assertThatThrownBy(() -> paymentService.processWebhook(validRaw, validSig, now))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        // Wrong amount (rolls back webhook_events insert!)
        String wrongAmt = "{\"id\":\"evt-amt\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"order-123\",\"amount\":499}}";
        String wrongAmtSig = verifier.buildTimestampedHeader(now.getEpochSecond(), wrongAmt);
        assertThatThrownBy(() -> paymentService.processWebhook(wrongAmt, wrongAmtSig, now))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
        assertThat(db.hasWebhookEvent("evt-amt")).isFalse();

        // Unknown order (rolls back webhook_events insert!)
        String unknownOrd = "{\"id\":\"evt-unk\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"order-missing\",\"amount\":500}}";
        String unknownOrdSig = verifier.buildTimestampedHeader(now.getEpochSecond(), unknownOrd);
        assertThatThrownBy(() -> paymentService.processWebhook(unknownOrd, unknownOrdSig, now))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThat(db.hasWebhookEvent("evt-unk")).isFalse();

        // Unsupported event type
        String unsupported = "{\"id\":\"evt-badtype\",\"type\":\"payment.chargeback\",\"data\":{\"order_id\":\"order-123\",\"amount\":500}}";
        String unsupportedSig = verifier.buildTimestampedHeader(now.getEpochSecond(), unsupported);
        assertThatThrownBy(() -> paymentService.processWebhook(unsupported, unsupportedSig, now))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void failedPaymentBlocksRestaurantAcceptance() {
        String failRaw = "{\"id\":\"evt-fail-1\",\"type\":\"payment.failed\",\"data\":{\"order_id\":\"order-123\",\"amount\":500}}";
        String failSig = verifier.buildTimestampedHeader(now.getEpochSecond(), failRaw);
        paymentService.processWebhook(failRaw, failSig, now);
        assertThat(db.paymentStatus("order-123")).isEqualTo("FAILED");

        assertThatThrownBy(() -> orderController.updateOrderStatus(
                restaurantUser, "order-123", new Phase2OrderController.UpdateOrderStatusRequest(OrderStatus.ACCEPTED, "try")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.PAYMENT_REQUIRED));
    }

    @Test
    void concurrentDuplicateWebhooksProcessExactlyOnce() throws Exception {
        String raw = "{\"id\":\"evt-race-1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"order-123\",\"amount\":500}}";
        String sig = verifier.buildTimestampedHeader(now.getEpochSecond(), raw);

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    paymentService.processWebhook(raw, sig, now);
                    succeeded.incrementAndGet();
                } catch (ResponseStatusException ex) {
                    if (ex.getStatusCode() == HttpStatus.CONFLICT) {
                        conflicts.incrementAndGet();
                    } else {
                        throw ex;
                    }
                }
                return null;
            }));
        }

        ready.await();
        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();

        assertThat(succeeded.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(threads - 1);
        assertThat(db.transactionCount()).isEqualTo(1);
    }

    private static final class InMemoryPaymentDb implements SqlDatabaseClient {
        private final Map<String, Map<String, Object>> orders = new HashMap<>();
        private final Map<String, Map<String, Object>> paymentsByOrder = new HashMap<>();
        private final Set<String> webhookEvents = ConcurrentHashMap.newKeySet();
        private final List<String> transactions = new ArrayList<>();

        void seedOrder(String id, String customerId, String restaurantId, long total, String currency, String status) {
            Map<String, Object> row = new HashMap<>();
            row.put("id", id);
            row.put("customer_id", customerId);
            row.put("restaurant_id", restaurantId);
            row.put("assigned_rider_id", null);
            row.put("subtotal_cents", total);
            row.put("delivery_fee_cents", 0L);
            row.put("total_cents", total);
            row.put("currency", currency);
            row.put("status", status);
            row.put("delivery_address", "1 Test St");
            row.put("version", 0L);
            row.put("created_at", "2026-12-21T20:00:00Z");
            row.put("updated_at", "2026-12-21T20:00:00Z");
            orders.put(id, row);
        }

        String paymentStatus(String orderId) {
            Map<String, Object> p = paymentsByOrder.get(orderId);
            return p == null ? null : (String) p.get("status");
        }

        int webhookEventCount() {
            return webhookEvents.size();
        }

        boolean hasWebhookEvent(String id) {
            return webhookEvents.contains(id);
        }

        int transactionCount() {
            return transactions.size();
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
                        : new SqlResult(new ArrayList<>(row.keySet()), List.of(new SqlRow(new LinkedHashMap<>(row))), 0L, null);
            }
            return new SqlResult(List.of(), List.of(), 0L, null);
        }

        @Override
        public List<SqlResult> executeTransaction(List<SqlStatement> statements) {
            return List.of();
        }

        @Override
        public synchronized <T> T inTransaction(Function<SqlTransaction, T> work) {
            Set<String> evtSnap = ConcurrentHashMap.newKeySet();
            evtSnap.addAll(webhookEvents);
            Map<String, Map<String, Object>> paySnap = new HashMap<>();
            paymentsByOrder.forEach((k, v) -> paySnap.put(k, new HashMap<>(v)));
            Map<String, Map<String, Object>> ordSnap = new HashMap<>();
            orders.forEach((k, v) -> ordSnap.put(k, new HashMap<>(v)));
            List<String> txSnap = new ArrayList<>(transactions);

            boolean[] rolledBack = {false};
            Runnable restore = () -> {
                webhookEvents.clear();
                webhookEvents.addAll(evtSnap);
                paymentsByOrder.clear();
                paymentsByOrder.putAll(paySnap);
                orders.clear();
                orders.putAll(ordSnap);
                transactions.clear();
                transactions.addAll(txSnap);
            };

            SqlTransaction tx = new SqlTransaction() {
                @Override
                public SqlResult execute(SqlStatement stmt) {
                    String sql = stmt.sql().trim();
                    if (sql.startsWith("INSERT OR IGNORE INTO webhook_events")) {
                        String eventId = text(stmt, 0);
                        boolean added = webhookEvents.add(eventId);
                        return new SqlResult(List.of(), List.of(), added ? 1L : 0L, null);
                    }
                    if (sql.contains("FROM orders") && sql.contains("WHERE id = ?")) {
                        String id = text(stmt, 0);
                        Map<String, Object> row = orders.get(id);
                        return row == null
                                ? new SqlResult(List.of(), List.of(), 0L, null)
                                : new SqlResult(new ArrayList<>(row.keySet()), List.of(new SqlRow(new LinkedHashMap<>(row))), 0L, null);
                    }
                    if (sql.contains("FROM payments") && sql.contains("WHERE order_id = ?")) {
                        String oid = text(stmt, 0);
                        Map<String, Object> p = paymentsByOrder.get(oid);
                        return p == null
                                ? new SqlResult(List.of(), List.of(), 0L, null)
                                : new SqlResult(new ArrayList<>(p.keySet()), List.of(new SqlRow(new LinkedHashMap<>(p))), 0L, null);
                    }
                    if (sql.startsWith("INSERT INTO payments")) {
                        Map<String, Object> p = new HashMap<>();
                        p.put("id", text(stmt, 0));
                        p.put("order_id", text(stmt, 1));
                        p.put("provider_payment_id", text(stmt, 2));
                        p.put("webhook_event_id", text(stmt, 3));
                        p.put("amount_cents", num(stmt, 4));
                        p.put("currency", text(stmt, 5));
                        p.put("status", text(stmt, 6));
                        paymentsByOrder.put(text(stmt, 1), p);
                        return new SqlResult(List.of(), List.of(), 1L, null);
                    }
                    if (sql.startsWith("UPDATE payments")) {
                        String status = text(stmt, 0);
                        String pid = text(stmt, 5);
                        String expected = text(stmt, 6);
                        for (Map<String, Object> p : paymentsByOrder.values()) {
                            if (pid.equals(p.get("id")) && expected.equals(p.get("status"))) {
                                p.put("status", status);
                                return new SqlResult(List.of(), List.of(), 1L, null);
                            }
                        }
                        return new SqlResult(List.of(), List.of(), 0L, null);
                    }
                    if (sql.startsWith("INSERT INTO payment_transactions")) {
                        transactions.add(text(stmt, 0));
                        return new SqlResult(List.of(), List.of(), 1L, null);
                    }
                    if (sql.startsWith("UPDATE orders")) {
                        String newStatus = text(stmt, 0);
                        String orderId = text(stmt, 2);
                        Map<String, Object> row = orders.get(orderId);
                        if (row == null) {
                            return new SqlResult(List.of(), List.of(), 0L, null);
                        }
                        row.put("status", newStatus);
                        row.put("version", (long) row.get("version") + 1);
                        return new SqlResult(List.of(), List.of(), 1L, null);
                    }
                    return new SqlResult(List.of(), List.of(), 1L, null);
                }

                @Override
                public void rollback() {
                    rolledBack[0] = true;
                    restore.run();
                }
            };

            try {
                T out = work.apply(tx);
                if (rolledBack[0]) {
                    restore.run();
                }
                return out;
            } catch (RuntimeException ex) {
                restore.run();
                throw ex;
            }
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
