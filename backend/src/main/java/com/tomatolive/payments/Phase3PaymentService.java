package com.tomatolive.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.PaymentStateMachine;
import com.tomatolive.domain.PaymentStatus;
import com.tomatolive.sse.OrderEventHub;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Transactional Phase 3 payment & webhook processor.
 * Guarantees:
 *   - Raw request body HMAC-SHA256 verification before JSON parsing.
 *   - Timestamp replay window enforcement.
 *   - Atomic event_id deduplication in webhook_events.
 *   - Strict order existence and exact amount matching.
 *   - Legal PaymentStateMachine transitions persisted across payments + payment_transactions.
 */
@Service
public class Phase3PaymentService {

    private static final Set<String> SUPPORTED_EVENTS = Set.of(
            "payment.succeeded",
            "payment.failed",
            "payment.refunded"
    );

    private final SqlDatabaseClient db;
    private final WebhookSignatureVerifier signatureVerifier;
    private final ObjectMapper objectMapper;
    private final OrderEventHub eventHub;

    public Phase3PaymentService(
            SqlDatabaseClient db,
            WebhookSignatureVerifier signatureVerifier,
            ObjectMapper objectMapper,
            OrderEventHub eventHub
    ) {
        this.db = db;
        this.signatureVerifier = signatureVerifier;
        this.objectMapper = objectMapper;
        this.eventHub = eventHub;
    }

    public InitiatePaymentResult initiatePayment(String orderId, String callerCustomerId, boolean isAdmin, Instant now) {
        SqlRow orderRow = db.execute(SqlStatement.of("""
                SELECT id, customer_id, total_cents, currency, status
                FROM orders
                WHERE id = ?
                """, SqlParameter.text(orderId))).firstRow()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));

        if (!isAdmin && !orderRow.getString("customer_id").equals(callerCustomerId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Order belongs to another customer");
        }
        String orderStatus = orderRow.getString("status");
        if ("CANCELLED".equals(orderStatus) || "DELIVERED".equals(orderStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot initiate payment for " + orderStatus + " order");
        }

        long amountCents = orderRow.getLong("total_cents");
        String currency = orderRow.getString("currency");
        String nowIso = now.toString();

        Optional<SqlRow> existingOpt = db.execute(SqlStatement.of("""
                SELECT id, provider_payment_id, status
                FROM payments
                WHERE order_id = ?
                """, SqlParameter.text(orderId))).firstRow();

        if (existingOpt.isPresent()) {
            SqlRow existing = existingOpt.get();
            PaymentStatus currentStatus = PaymentStatus.valueOf(existing.getString("status"));
            String paymentId = existing.getString("id");
            String providerRef = existing.getString("provider_payment_id");
            if (currentStatus.isPaid()) {
                return new InitiatePaymentResult(paymentId, orderId, amountCents, currency, currentStatus, providerRef);
            }
            if (currentStatus == PaymentStatus.PENDING) {
                return new InitiatePaymentResult(paymentId, orderId, amountCents, currency, PaymentStatus.PENDING, providerRef);
            }
            // Retry allowed strictly from FAILED -> PENDING
            PaymentStateMachine.requireTransition(currentStatus, PaymentStatus.PENDING);
            String newRef = "mock_pay_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            db.inTransaction(tx -> {
                SqlResult updated = tx.execute(SqlStatement.of("""
                        UPDATE payments
                        SET status = 'PENDING',
                            provider_payment_id = ?,
                            updated_at = ?
                        WHERE id = ? AND status = 'FAILED'
                        """,
                        SqlParameter.text(newRef),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(paymentId)
                ));
                if (updated.affectedRowCount() != 1L) {
                    tx.rollback();
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment state changed concurrently");
                }
                tx.execute(SqlStatement.of("""
                        INSERT INTO payment_transactions (
                            id, payment_id, order_id, provider_reference, webhook_event_id,
                            event_type, amount_cents, currency, status, raw_summary, created_at, processed_at
                        ) VALUES (?, ?, ?, ?, NULL, 'payment.initiated', ?, ?, 'PENDING', 'Payment retry initiated', ?, NULL)
                        """,
                        SqlParameter.text(UUID.randomUUID().toString()),
                        SqlParameter.text(paymentId),
                        SqlParameter.text(orderId),
                        SqlParameter.text(newRef),
                        SqlParameter.integer(amountCents),
                        SqlParameter.text(currency),
                        SqlParameter.text(nowIso)
                ));
                return null;
            });
            return new InitiatePaymentResult(paymentId, orderId, amountCents, currency, PaymentStatus.PENDING, newRef);
        }

        String paymentId = "pay-" + UUID.randomUUID();
        String providerRef = "mock_pay_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);

        db.inTransaction(tx -> {
            tx.execute(SqlStatement.of("""
                    INSERT INTO payments (
                        id, order_id, provider_payment_id, webhook_event_id,
                        amount_cents, currency, status, created_at, updated_at, processed_at
                    ) VALUES (?, ?, ?, NULL, ?, ?, 'PENDING', ?, ?, NULL)
                    """,
                    SqlParameter.text(paymentId),
                    SqlParameter.text(orderId),
                    SqlParameter.text(providerRef),
                    SqlParameter.integer(amountCents),
                    SqlParameter.text(currency),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(nowIso)
            ));
            tx.execute(SqlStatement.of("""
                    INSERT INTO payment_transactions (
                        id, payment_id, order_id, provider_reference, webhook_event_id,
                        event_type, amount_cents, currency, status, raw_summary, created_at, processed_at
                    ) VALUES (?, ?, ?, ?, NULL, 'payment.initiated', ?, ?, 'PENDING', 'Payment initiated', ?, NULL)
                    """,
                    SqlParameter.text(UUID.randomUUID().toString()),
                    SqlParameter.text(paymentId),
                    SqlParameter.text(orderId),
                    SqlParameter.text(providerRef),
                    SqlParameter.integer(amountCents),
                    SqlParameter.text(currency),
                    SqlParameter.text(nowIso)
            ));
            return null;
        });

        return new InitiatePaymentResult(paymentId, orderId, amountCents, currency, PaymentStatus.PENDING, providerRef);
    }

    /**
     * Verifies and atomically processes an incoming Phase 3 webhook using the exact raw body bytes.
     */
    public WebhookOutcome processWebhook(String rawBody, String xSignatureHeader, Instant now) {
        // 1. Verify HMAC-SHA256 signature & timestamp BEFORE parsing JSON
        WebhookSignatureVerifier.VerificationResult sig =
                signatureVerifier.verifyTimestamped(rawBody, xSignatureHeader, now);
        if (!sig.valid()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, sig.error());
        }

        // 2. Parse raw JSON payload strictly after signature verification succeeds
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed webhook JSON payload");
        }

        String eventId = root.path("id").asText("").trim();
        String eventType = root.path("type").asText("").trim();
        JsonNode data = root.path("data");
        String orderId = data.path("order_id").asText("").trim();
        JsonNode amountNode = data.get("amount");

        if (eventId.isBlank() || eventType.isBlank() || orderId.isBlank() || amountNode == null || !amountNode.canConvertToLong()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Webhook payload requires id, type, data.order_id, and integer data.amount");
        }
        if (!SUPPORTED_EVENTS.contains(eventType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported webhook event type: " + eventType);
        }

        long amountCents = amountNode.asLong();
        if (amountCents < 0L) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Webhook amount cannot be negative");
        }

        PaymentStatus targetStatus = switch (eventType) {
            case "payment.succeeded" -> PaymentStatus.SUCCESS;
            case "payment.failed" -> PaymentStatus.FAILED;
            case "payment.refunded" -> PaymentStatus.REFUNDED;
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported event type: " + eventType);
        };

        String nowIso = now.toString();
        String payloadSha = sha256(rawBody);

        // 3. Atomic transaction enforcing event uniqueness, order existence, amount match, and legal transition
        WebhookOutcome outcome = db.inTransaction(tx -> {
            // Replay / duplicate event guard via UNIQUE primary key on webhook_events
            SqlResult eventInsert = tx.execute(SqlStatement.of("""
                    INSERT OR IGNORE INTO webhook_events (
                        event_id, event_type, order_id, amount_cents,
                        signature_timestamp, payload_sha256, status, created_at, processed_at
                    ) VALUES (?, ?, ?, ?, ?, ?, 'PROCESSED', ?, ?)
                    """,
                    SqlParameter.text(eventId),
                    SqlParameter.text(eventType),
                    SqlParameter.text(orderId),
                    SqlParameter.integer(amountCents),
                    SqlParameter.integer(sig.timestampSeconds()),
                    SqlParameter.text(payloadSha),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(nowIso)
            ));
            if (eventInsert.affectedRowCount() != 1L) {
                tx.rollback();
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Duplicate or replayed webhook event: " + eventId);
            }

            // Validate order exists and amount matches strictly
            SqlRow orderRow = tx.execute(SqlStatement.of("""
                    SELECT id, total_cents, currency, status
                    FROM orders
                    WHERE id = ?
                    """, SqlParameter.text(orderId))).firstRow()
                    .orElseThrow(() -> {
                        tx.rollback();
                        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown order: " + orderId);
                    });

            long orderTotal = orderRow.getLong("total_cents");
            if (orderTotal != amountCents) {
                tx.rollback();
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Webhook amount mismatch: expected " + orderTotal + " but received " + amountCents);
            }

            String currency = orderRow.getString("currency");
            String providerRef = data.hasNonNull("provider_reference")
                    ? data.get("provider_reference").asText()
                    : "evt_" + eventId;

            Optional<SqlRow> payOpt = tx.execute(SqlStatement.of("""
                    SELECT id, status, provider_payment_id
                    FROM payments
                    WHERE order_id = ?
                    """, SqlParameter.text(orderId))).firstRow();

            String paymentId;
            PaymentStatus currentStatus;
            if (payOpt.isEmpty()) {
                // Only allow auto-creating payment row for payment.succeeded/failed on valid existing order
                if (targetStatus == PaymentStatus.REFUNDED) {
                    tx.rollback();
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot refund an unpaid order");
                }
                paymentId = "pay-" + UUID.randomUUID();
                currentStatus = PaymentStatus.PENDING;
                tx.execute(SqlStatement.of("""
                        INSERT INTO payments (
                            id, order_id, provider_payment_id, webhook_event_id,
                            amount_cents, currency, status, created_at, updated_at, processed_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        SqlParameter.text(paymentId),
                        SqlParameter.text(orderId),
                        SqlParameter.text(providerRef),
                        SqlParameter.text(eventId),
                        SqlParameter.integer(amountCents),
                        SqlParameter.text(currency),
                        SqlParameter.text(targetStatus.name()),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso)
                ));
            } else {
                SqlRow payRow = payOpt.get();
                paymentId = payRow.getString("id");
                currentStatus = PaymentStatus.valueOf(payRow.getString("status"));
                if (payRow.getString("provider_payment_id") != null && !payRow.getString("provider_payment_id").isBlank()) {
                    providerRef = payRow.getString("provider_payment_id");
                }
                if (!PaymentStateMachine.canTransition(currentStatus, targetStatus)) {
                    tx.rollback();
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Illegal payment transition from " + currentStatus + " to " + targetStatus);
                }

                SqlResult payUpdate = tx.execute(SqlStatement.of("""
                        UPDATE payments
                        SET status = ?,
                            webhook_event_id = ?,
                            provider_payment_id = ?,
                            updated_at = ?,
                            processed_at = ?
                        WHERE id = ?
                          AND status = ?
                        """,
                        SqlParameter.text(targetStatus.name()),
                        SqlParameter.text(eventId),
                        SqlParameter.text(providerRef),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(paymentId),
                        SqlParameter.text(currentStatus.name())
                ));
                if (payUpdate.affectedRowCount() != 1L) {
                    tx.rollback();
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Concurrent payment update rejected");
                }
            }

            tx.execute(SqlStatement.of("""
                    INSERT INTO payment_transactions (
                        id, payment_id, order_id, provider_reference, webhook_event_id,
                        event_type, amount_cents, currency, status, raw_summary, created_at, processed_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    SqlParameter.text(UUID.randomUUID().toString()),
                    SqlParameter.text(paymentId),
                    SqlParameter.text(orderId),
                    SqlParameter.text(providerRef),
                    SqlParameter.text(eventId),
                    SqlParameter.text(eventType),
                    SqlParameter.integer(amountCents),
                    SqlParameter.text(currency),
                    SqlParameter.text(targetStatus.name()),
                    SqlParameter.text("Verified webhook " + eventType),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(nowIso)
            ));

            String historyNote = switch (targetStatus) {
                case SUCCESS -> "Verified payment webhook succeeded (eligible for restaurant acceptance)";
                case FAILED -> "Payment webhook failed; order remains unpaid";
                case REFUNDED -> "Verified payment refund processed";
                default -> "Payment updated";
            };
            String currentOrderStatus = orderRow.getString("status");
            tx.execute(SqlStatement.of("""
                    INSERT INTO order_status_history (
                        id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
                    ) VALUES (?, ?, ?, ?, 'PAYMENT_WEBHOOK', ?, ?, ?)
                    """,
                    SqlParameter.text(UUID.randomUUID().toString()),
                    SqlParameter.text(orderId),
                    SqlParameter.text(currentOrderStatus),
                    SqlParameter.text(currentOrderStatus),
                    SqlParameter.text(eventId),
                    SqlParameter.text(historyNote),
                    SqlParameter.text(nowIso)
            ));

            return new WebhookOutcome(true, eventId, eventType, paymentId, orderId, amountCents, targetStatus, providerRef, now);
        });

        eventHub.publish(outcome.orderId(), "payment.status", Map.of(
                "orderId", outcome.orderId(),
                "paymentId", outcome.paymentId(),
                "status", outcome.paymentStatus().name(),
                "eventId", outcome.eventId(),
                "timestamp", nowIso
        ));
        return outcome;
    }

    public Map<String, Object> getPaymentDetailsForOrder(String orderId, String callerCustomerId, String callerRestaurantId, boolean isAdmin) {
        SqlRow orderRow = db.execute(SqlStatement.of(
                "SELECT id, customer_id, restaurant_id, total_cents, currency FROM orders WHERE id = ?",
                SqlParameter.text(orderId)
        )).firstRow().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));

        boolean ownsAsCustomer = callerCustomerId != null && callerCustomerId.equals(orderRow.getString("customer_id"));
        boolean ownsAsRestaurant = callerRestaurantId != null && callerRestaurantId.equals(orderRow.getString("restaurant_id"));
        if (!isAdmin && !ownsAsCustomer && !ownsAsRestaurant) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not authorized to inspect payment for this order");
        }

        Optional<SqlRow> payOpt = db.execute(SqlStatement.of("""
                SELECT id, order_id, provider_payment_id, webhook_event_id,
                       amount_cents, currency, status, created_at, updated_at, processed_at
                FROM payments
                WHERE order_id = ?
                """, SqlParameter.text(orderId))).firstRow();

        List<Map<String, Object>> transactions = db.execute(SqlStatement.of("""
                SELECT id, payment_id, order_id, provider_reference, webhook_event_id,
                       event_type, amount_cents, currency, status, raw_summary, created_at, processed_at
                FROM payment_transactions
                WHERE order_id = ?
                ORDER BY created_at DESC
                """, SqlParameter.text(orderId))).rows().stream().map(SqlRow::values).toList();

        return Map.of(
                "orderId", orderId,
                "orderTotalCents", orderRow.getLong("total_cents"),
                "currency", orderRow.getString("currency"),
                "payment", payOpt.map(SqlRow::values).orElse(Map.of("status", "UNPAID")),
                "transactions", transactions
        );
    }

    public List<Map<String, Object>> listCustomerPaymentHistory(String customerId, boolean isAdmin) {
        SqlResult res = isAdmin
                ? db.execute(SqlStatement.of("""
                        SELECT p.id, p.order_id, p.provider_payment_id, p.webhook_event_id,
                               p.amount_cents, p.currency, p.status, p.created_at, p.updated_at, p.processed_at
                        FROM payments p
                        ORDER BY p.updated_at DESC
                        LIMIT 100
                        """))
                : db.execute(SqlStatement.of("""
                        SELECT p.id, p.order_id, p.provider_payment_id, p.webhook_event_id,
                               p.amount_cents, p.currency, p.status, p.created_at, p.updated_at, p.processed_at
                        FROM payments p
                        JOIN orders o ON o.id = p.order_id
                        WHERE o.customer_id = ?
                        ORDER BY p.updated_at DESC
                        LIMIT 100
                        """, SqlParameter.text(customerId)));
        return res.rows().stream().map(SqlRow::values).toList();
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public record InitiatePaymentResult(
            String paymentId,
            String orderId,
            long amount,
            String currency,
            PaymentStatus status,
            String providerReference
    ) {}

    public record WebhookOutcome(
            boolean received,
            String eventId,
            String eventType,
            String paymentId,
            String orderId,
            long amount,
            PaymentStatus paymentStatus,
            String providerReference,
            Instant processedAt
    ) {}
}
