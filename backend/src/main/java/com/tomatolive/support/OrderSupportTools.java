package com.tomatolive.support;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStatusHistoryRecord;
import com.tomatolive.domain.PaymentRecord;
import com.tomatolive.domain.UserRole;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.OrderStatusHistoryRepository;
import com.tomatolive.repository.PaymentRepository;
import com.tomatolive.security.AuthenticatedUser;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Controlled, ownership-enforced backend tools exposing order status, timeline,
 * dispatch history, payment status, and delay reason classification to AI customer support.
 * Never grants unrestricted SQL access and never trusts caller-supplied customer IDs.
 */
@Service
public class OrderSupportTools {

    private final SqlDatabaseClient db;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final DelayClassificationService delayClassifier;

    public OrderSupportTools(
            SqlDatabaseClient db,
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            OrderStatusHistoryRepository historyRepository,
            DelayClassificationService delayClassifier
    ) {
        this.db = db;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.historyRepository = historyRepository;
        this.delayClassifier = delayClassifier;
    }

    public Optional<OrderRecord> findAuthorizedOrder(String orderId, AuthenticatedUser caller) {
        if (caller == null || orderId == null || orderId.isBlank()) {
            return Optional.empty();
        }
        return orderRepository.findById(orderId.trim())
                .filter(o -> isAuthorized(o, caller));
    }

    public Optional<OrderRecord> findMostRecentOrder(AuthenticatedUser caller) {
        if (caller == null) {
            return Optional.empty();
        }
        SqlResult res;
        if (caller.role() == UserRole.RIDER && caller.riderId() != null) {
            res = db.execute(SqlStatement.of("""
                    SELECT id
                    FROM orders
                    WHERE assigned_rider_id = ?
                    ORDER BY created_at DESC
                    LIMIT 1
                    """, SqlParameter.text(caller.riderId())));
        } else if (caller.role() == UserRole.RESTAURANT && caller.restaurantId() != null) {
            res = db.execute(SqlStatement.of("""
                    SELECT id
                    FROM orders
                    WHERE restaurant_id = ?
                    ORDER BY created_at DESC
                    LIMIT 1
                    """, SqlParameter.text(caller.restaurantId())));
        } else {
            String customerId = caller.customerId() != null ? caller.customerId() : caller.userId();
            res = db.execute(SqlStatement.of("""
                    SELECT id
                    FROM orders
                    WHERE customer_id = ?
                    ORDER BY created_at DESC
                    LIMIT 1
                    """, SqlParameter.text(customerId)));
        }
        return res.firstRow()
                .map(r -> r.getString("id"))
                .flatMap(orderRepository::findById);
    }

    public Map<String, Object> getOrderStatus(String orderId, AuthenticatedUser caller) {
        Optional<OrderRecord> orderOpt = findAuthorizedOrder(orderId, caller);
        if (orderOpt.isEmpty()) {
            return Map.of("found", false, "error", "Order not found or not accessible");
        }
        OrderRecord order = orderOpt.get();
        return Map.of(
                "found", true,
                "orderId", order.id(),
                "status", order.status().name(),
                "riderAssigned", order.assignedRiderId() != null,
                "totalCents", order.totalCents(),
                "currency", order.currency(),
                "updatedAt", order.updatedAt().toString()
        );
    }

    public Map<String, Object> getOrderTimeline(String orderId, AuthenticatedUser caller) {
        if (findAuthorizedOrder(orderId, caller).isEmpty()) {
            return Map.of("found", false, "error", "Order not found or not accessible");
        }
        List<OrderStatusHistoryRecord> history = historyRepository.findByOrderId(orderId);
        List<Map<String, Object>> steps = history.stream()
                .map(h -> Map.<String, Object>of(
                        "fromStatus", h.fromStatus() == null ? "" : h.fromStatus(),
                        "toStatus", h.toStatus().name(),
                        "note", h.note(),
                        "timestamp", h.createdAt().toString()
                ))
                .toList();
        return Map.of("found", true, "orderId", orderId, "steps", steps);
    }

    public Map<String, Object> getDispatchHistory(String orderId, AuthenticatedUser caller) {
        if (findAuthorizedOrder(orderId, caller).isEmpty()) {
            return Map.of("found", false, "error", "Order not found or not accessible");
        }
        // Only expose anonymized dispatch counts & timestamps (no private rider identifiers/PII)
        SqlResult res = db.execute(SqlStatement.of("""
                SELECT status, attempt_number, created_at, responded_at, expires_at
                FROM dispatch_offers
                WHERE order_id = ?
                ORDER BY created_at ASC
                """, SqlParameter.text(orderId)));
        List<Map<String, Object>> offers = res.rows().stream()
                .map(SqlRow::values)
                .toList();
        long expired = res.rows().stream().filter(r -> "EXPIRED".equals(r.getString("status"))).count();
        long rejected = res.rows().stream().filter(r -> "REJECTED".equals(r.getString("status"))).count();
        return Map.of(
                "found", true,
                "orderId", orderId,
                "totalOffers", offers.size(),
                "expiredOffers", expired,
                "rejectedOffers", rejected,
                "offers", offers
        );
    }

    public Map<String, Object> getPaymentStatus(String orderId, AuthenticatedUser caller) {
        if (findAuthorizedOrder(orderId, caller).isEmpty()) {
            return Map.of("found", false, "error", "Order not found or not accessible");
        }
        Optional<PaymentRecord> paymentOpt = paymentRepository.findByOrderId(orderId);
        if (paymentOpt.isEmpty()) {
            return Map.of("found", true, "orderId", orderId, "paymentStatus", "UNPAID");
        }
        PaymentRecord p = paymentOpt.get();
        return Map.of(
                "found", true,
                "orderId", orderId,
                "paymentStatus", p.status().name(),
                "amountCents", p.amountCents(),
                "currency", p.currency(),
                "updatedAt", p.updatedAt().toString()
        );
    }

    public Map<String, Object> classifyDelayReason(String orderId, AuthenticatedUser caller) {
        if (findAuthorizedOrder(orderId, caller).isEmpty()) {
            return Map.of("found", false, "error", "Order not found or not accessible");
        }
        DelayClassificationService.DelayClassificationResult result =
                delayClassifier.classifyAndPersist(orderId, Instant.now());
        return Map.of(
                "found", true,
                "orderId", orderId,
                "category", result.category().name(),
                "confidence", result.confidence(),
                "summary", result.summary(),
                "evidence", result.evidence(),
                "source", result.source(),
                "classifiedAt", result.classifiedAt().toString()
        );
    }

    public boolean isAuthorized(OrderRecord order, AuthenticatedUser caller) {
        if (caller.role() == UserRole.ADMIN) {
            return true;
        }
        if (caller.role() == UserRole.CUSTOMER) {
            String callerCustomerId = caller.customerId() != null ? caller.customerId() : caller.userId();
            return order.customerId().equals(callerCustomerId);
        }
        if (caller.role() == UserRole.RESTAURANT) {
            return caller.restaurantId() != null && caller.restaurantId().equals(order.restaurantId());
        }
        if (caller.role() == UserRole.RIDER) {
            return caller.riderId() != null && caller.riderId().equals(order.assignedRiderId());
        }
        return false;
    }
}
