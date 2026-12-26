package com.tomatolive.payments;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.dispatch.DispatchEventPublisher;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.PaymentRepository;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.sse.OrderEventHub;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Payment webhook handler verifying HMAC-SHA256 signatures with PAYMENT_WEBHOOK_SECRET.
 * Deduplicates webhook events, atomically marks payment SUCCEEDED and order PENDING_ASSIGNMENT,
 * writes the transactional dispatch outbox row, and publishes to RabbitMQ + SSE.
 */
@RestController
@RequestMapping("/api/v1/payments")
public class PaymentWebhookController {

    private final WebhookSignatureVerifier signatureVerifier;
    private final ObjectMapper objectMapper;
    private final SqlDatabaseClient db;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final RestaurantRepository restaurantRepository;
    private final DispatchEventPublisher dispatchPublisher;
    private final OrderEventHub eventHub;

    public PaymentWebhookController(
            WebhookSignatureVerifier signatureVerifier,
            ObjectMapper objectMapper,
            SqlDatabaseClient db,
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            RestaurantRepository restaurantRepository,
            DispatchEventPublisher dispatchPublisher,
            OrderEventHub eventHub
    ) {
        this.signatureVerifier = signatureVerifier;
        this.objectMapper = objectMapper;
        this.db = db;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.restaurantRepository = restaurantRepository;
        this.dispatchPublisher = dispatchPublisher;
        this.eventHub = eventHub;
    }

    @PostMapping("/webhook")
    public ResponseEntity<Map<String, Object>> handleWebhook(
            @RequestHeader(value = "X-Tomato-Signature", required = false) String signature,
            @RequestBody String rawPayload
    ) {
        if (!signatureVerifier.verify(rawPayload, signature)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid payment webhook signature");
        }

        PaymentWebhookPayload payload;
        try {
            payload = objectMapper.readValue(rawPayload, PaymentWebhookPayload.class);
        } catch (JsonProcessingException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed webhook payload");
        }

        if (payload.eventId() == null || payload.eventId().isBlank()
                || payload.orderId() == null || payload.orderId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "eventId and orderId are required");
        }

        // Deduplicate already-processed webhook event IDs
        if (paymentRepository.findByWebhookEventId(payload.eventId()).isPresent()) {
            return ResponseEntity.ok(Map.of("received", true, "duplicate", true, "eventId", payload.eventId()));
        }

        Instant now = Instant.now();
        String nowIso = now.toString();

        if ("SUCCEEDED".equalsIgnoreCase(payload.status())) {
            OrderRecord order = orderRepository.findById(payload.orderId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
            RestaurantRecord restaurant = restaurantRepository.findById(order.restaurantId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Restaurant not found"));

            String dispatchEventId = UUID.randomUUID().toString();
            DispatchEventPublisher.OrderDispatchEvent dispatchEvent = new DispatchEventPublisher.OrderDispatchEvent(
                    dispatchEventId,
                    order.id(),
                    restaurant.id(),
                    restaurant.pickupLatitude(),
                    restaurant.pickupLongitude(),
                    now
            );
            String dispatchJson = writeJson(dispatchEvent);

            boolean transitioned = db.inTransaction(tx -> {
                SqlResult payUpdate = tx.execute(SqlStatement.of("""
                        UPDATE payments
                        SET status = 'SUCCEEDED',
                            provider_payment_id = ?,
                            webhook_event_id = ?,
                            updated_at = ?
                        WHERE order_id = ?
                          AND status = 'PENDING'
                        """,
                        SqlParameter.text(payload.providerPaymentId()),
                        SqlParameter.text(payload.eventId()),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(order.id())
                ));
                if (payUpdate.affectedRowCount() != 1L) {
                    tx.rollback();
                    return false;
                }

                SqlResult ordUpdate = tx.execute(SqlStatement.of("""
                        UPDATE orders
                        SET status = 'PENDING_ASSIGNMENT',
                            version = version + 1,
                            updated_at = ?
                        WHERE id = ?
                          AND status = 'CREATED'
                        """,
                        SqlParameter.text(nowIso),
                        SqlParameter.text(order.id())
                ));
                if (ordUpdate.affectedRowCount() != 1L) {
                    tx.rollback();
                    return false;
                }

                tx.execute(SqlStatement.of("""
                        INSERT INTO order_status_history (
                            id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
                        ) VALUES (?, ?, 'CREATED', 'PENDING_ASSIGNMENT', 'PAYMENT_WEBHOOK', ?, 'Payment confirmed; queued for rider dispatch', ?)
                        """,
                        SqlParameter.text(UUID.randomUUID().toString()),
                        SqlParameter.text(order.id()),
                        SqlParameter.text(payload.providerPaymentId()),
                        SqlParameter.text(nowIso)
                ));

                tx.execute(SqlStatement.of("""
                        INSERT INTO dispatch_events (
                            id, order_id, event_type, payload_json, status, attempts, created_at, updated_at
                        ) VALUES (?, ?, 'ORDER_DISPATCH_REQUESTED', ?, 'PENDING', 0, ?, ?)
                        """,
                        SqlParameter.text(dispatchEventId),
                        SqlParameter.text(order.id()),
                        SqlParameter.text(dispatchJson),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso)
                ));
                return true;
            });

            if (transitioned) {
                try {
                    dispatchPublisher.publishOrderDispatchRequested(dispatchEvent);
                } catch (RuntimeException ignored) {
                    // Transactional outbox row is committed; DispatchOutboxRelayScheduler will retry
                }
                eventHub.publish(order.id(), "order.status", Map.of(
                        "orderId", order.id(),
                        "status", OrderStatus.PENDING_ASSIGNMENT.name(),
                        "timestamp", nowIso
                ));
            }
            return ResponseEntity.ok(Map.of(
                    "received", true,
                    "transitioned", transitioned,
                    "orderId", order.id(),
                    "status", transitioned ? OrderStatus.PENDING_ASSIGNMENT.name() : order.status().name()
            ));
        }

        // FAILED webhook updates payment only without triggering dispatch
        db.execute(SqlStatement.of("""
                UPDATE payments
                SET status = 'FAILED',
                    provider_payment_id = ?,
                    webhook_event_id = ?,
                    updated_at = ?
                WHERE order_id = ?
                  AND status = 'PENDING'
                """,
                SqlParameter.text(payload.providerPaymentId()),
                SqlParameter.text(payload.eventId()),
                SqlParameter.text(nowIso),
                SqlParameter.text(payload.orderId())
        ));
        return ResponseEntity.ok(Map.of("received", true, "orderId", payload.orderId(), "status", "FAILED"));
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize dispatch event", ex);
        }
    }

    public record PaymentWebhookPayload(
            String eventId,
            String orderId,
            String providerPaymentId,
            String status
    ) {}
}
