package com.tomatolive.orders;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.IdempotencyRecord;
import com.tomatolive.domain.MenuItemRecord;
import com.tomatolive.domain.OfferRecord;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.OrderStatusHistoryRecord;
import com.tomatolive.domain.PaymentRecord;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.domain.UserRole;
import com.tomatolive.repository.IdempotencyRepository;
import com.tomatolive.repository.OfferRepository;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.OrderStatusHistoryRepository;
import com.tomatolive.repository.PaymentRepository;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.sse.OrderEventHub;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final SqlDatabaseClient db;
    private final RestaurantRepository restaurantRepository;
    private final OfferRepository offerRepository;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final IdempotencyRepository idempotencyRepository;
    private final OrderEventHub eventHub;
    private final ObjectMapper objectMapper;

    public OrderController(
            SqlDatabaseClient db,
            RestaurantRepository restaurantRepository,
            OfferRepository offerRepository,
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            OrderStatusHistoryRepository historyRepository,
            IdempotencyRepository idempotencyRepository,
            OrderEventHub eventHub,
            ObjectMapper objectMapper
    ) {
        this.db = db;
        this.restaurantRepository = restaurantRepository;
        this.offerRepository = offerRepository;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.historyRepository = historyRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.eventHub = eventHub;
        this.objectMapper = objectMapper;
    }

    @PostMapping
    public ResponseEntity<?> createOrder(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request
    ) {
        if (user == null || (user.role() != UserRole.CUSTOMER && user.role() != UserRole.ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only customers can place orders");
        }
        String customerId = user.customerId() != null ? user.customerId() : user.userId();
        Instant now = Instant.now();

        String normalizedKey = idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.trim();
        String requestHash = sha256(customerId + "|" + request.restaurantId() + "|" + request.deliveryAddress()
                + "|" + (request.offerCode() == null ? "" : request.offerCode()) + "|" + request.items());

        if (normalizedKey != null) {
            boolean claimed = idempotencyRepository.tryClaim(
                    normalizedKey, "POST /api/v1/orders", requestHash, Duration.ofHours(24), now);
            if (!claimed) {
                Optional<IdempotencyRecord> existing = idempotencyRepository.findByKey(normalizedKey);
                if (existing.isPresent()) {
                    IdempotencyRecord record = existing.get();
                    if (!record.requestHash().equals(requestHash)) {
                        throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                                "Idempotency-Key already used with a different request payload");
                    }
                    if ("COMPLETED".equals(record.status()) && record.responseCode() != null) {
                        return ResponseEntity.status(record.responseCode())
                                .contentType(MediaType.APPLICATION_JSON)
                                .body(record.responseBody());
                    }
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Order request is currently being processed");
                }
            }
        }

        try {
            OrderCreatedResponse created = executeOrderCreation(customerId, request, user, now);
            String json = objectMapper.writeValueAsString(created);
            if (normalizedKey != null) {
                idempotencyRepository.markCompleted(normalizedKey, HttpStatus.CREATED.value(), json, now);
            }
            return ResponseEntity.status(HttpStatus.CREATED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(json);
        } catch (RuntimeException | JsonProcessingException ex) {
            if (normalizedKey != null) {
                idempotencyRepository.markFailed(normalizedKey, now);
            }
            if (ex instanceof ResponseStatusException rse) {
                throw rse;
            }
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create order");
        }
    }

    private OrderCreatedResponse executeOrderCreation(
            String customerId,
            CreateOrderRequest request,
            AuthenticatedUser user,
            Instant now
    ) {
        RestaurantRecord restaurant = restaurantRepository.findById(request.restaurantId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Restaurant not found"));
        if (!restaurant.open()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Restaurant is currently closed");
        }

        List<String> requestedIds = request.items().stream().map(OrderItemRequest::menuItemId).distinct().toList();
        Map<String, MenuItemRecord> menuById = restaurantRepository
                .findMenuItemsByIds(restaurant.id(), requestedIds)
                .stream()
                .collect(Collectors.toMap(MenuItemRecord::id, m -> m));

        long subtotalCents = 0L;
        String currency = "USD";
        for (OrderItemRequest item : request.items()) {
            MenuItemRecord menuItem = menuById.get(item.menuItemId());
            if (menuItem == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Unavailable or unknown menu item: " + item.menuItemId());
            }
            subtotalCents += menuItem.priceCents() * item.quantity();
            currency = menuItem.currency();
        }

        OfferRecord offer = null;
        long discountCents = 0L;
        if (request.offerCode() != null && !request.offerCode().isBlank()) {
            offer = offerRepository.findByCode(request.offerCode().trim())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid offer code"));
            discountCents = offer.computeDiscountCents(subtotalCents, now);
            if (discountCents <= 0L) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Offer code is not eligible for this order");
            }
        }

        long finalSubtotal = subtotalCents;
        long finalDiscount = discountCents;
        long totalCents = finalSubtotal - finalDiscount;
        String finalCurrency = currency;
        String orderId = UUID.randomUUID().toString();
        String paymentId = UUID.randomUUID().toString();
        String nowIso = now.toString();
        OfferRecord finalOffer = offer;

        db.inTransaction(tx -> {
            if (finalOffer != null) {
                SqlResult offerUpdate = tx.execute(SqlStatement.of("""
                        UPDATE offers
                        SET used_count = used_count + 1,
                            version = version + 1,
                            updated_at = ?
                        WHERE id = ?
                          AND is_active = 1
                          AND (usage_limit IS NULL OR used_count < usage_limit)
                          AND version = ?
                        """,
                        SqlParameter.text(nowIso),
                        SqlParameter.text(finalOffer.id()),
                        SqlParameter.integer(finalOffer.version())
                ));
                if (offerUpdate.affectedRowCount() != 1L) {
                    tx.rollback();
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Offer usage limit reached or concurrently updated");
                }
            }

            tx.execute(SqlStatement.of("""
                    INSERT INTO orders (
                        id, customer_id, restaurant_id, assigned_rider_id, status,
                        subtotal_cents, discount_cents, offer_code,
                        total_cents, currency, delivery_address, version, created_at, updated_at
                    ) VALUES (?, ?, ?, NULL, 'CREATED', ?, ?, ?, ?, ?, ?, 0, ?, ?)
                    """,
                    SqlParameter.text(orderId),
                    SqlParameter.text(customerId),
                    SqlParameter.text(restaurant.id()),
                    SqlParameter.integer(finalSubtotal),
                    SqlParameter.integer(finalDiscount),
                    SqlParameter.text(finalOffer == null ? null : finalOffer.code()),
                    SqlParameter.integer(totalCents),
                    SqlParameter.text(finalCurrency),
                    SqlParameter.text(request.deliveryAddress().trim()),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(nowIso)
            ));

            for (OrderItemRequest item : request.items()) {
                MenuItemRecord menuItem = menuById.get(item.menuItemId());
                tx.execute(SqlStatement.of("""
                        INSERT INTO order_items (id, order_id, menu_item_id, quantity, unit_price_cents)
                        VALUES (?, ?, ?, ?, ?)
                        """,
                        SqlParameter.text(UUID.randomUUID().toString()),
                        SqlParameter.text(orderId),
                        SqlParameter.text(menuItem.id()),
                        SqlParameter.integer(item.quantity()),
                        SqlParameter.integer(menuItem.priceCents())
                ));
            }

            if (finalOffer != null) {
                tx.execute(SqlStatement.of("""
                        INSERT INTO offer_redemptions (id, offer_id, order_id, customer_id, discount_cents, redeemed_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """,
                        SqlParameter.text(UUID.randomUUID().toString()),
                        SqlParameter.text(finalOffer.id()),
                        SqlParameter.text(orderId),
                        SqlParameter.text(customerId),
                        SqlParameter.integer(finalDiscount),
                        SqlParameter.text(nowIso)
                ));
            }

            tx.execute(SqlStatement.of("""
                    INSERT INTO payments (id, order_id, amount_cents, currency, status, created_at, updated_at)
                    VALUES (?, ?, ?, ?, 'PENDING', ?, ?)
                    """,
                    SqlParameter.text(paymentId),
                    SqlParameter.text(orderId),
                    SqlParameter.integer(totalCents),
                    SqlParameter.text(finalCurrency),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(nowIso)
            ));

            tx.execute(SqlStatement.of("""
                    INSERT INTO order_status_history (
                        id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
                    ) VALUES (?, ?, NULL, 'CREATED', ?, ?, 'Order placed awaiting payment', ?)
                    """,
                    SqlParameter.text(UUID.randomUUID().toString()),
                    SqlParameter.text(orderId),
                    SqlParameter.text(user.role().name()),
                    SqlParameter.text(user.userId()),
                    SqlParameter.text(nowIso)
            ));
            return null;
        });

        return new OrderCreatedResponse(
                orderId,
                paymentId,
                OrderStatus.CREATED,
                finalSubtotal,
                finalDiscount,
                totalCents,
                finalCurrency,
                finalOffer == null ? null : finalOffer.code(),
                now
        );
    }

    @GetMapping
    public List<OrderSummary> listMyOrders(@AuthenticationPrincipal AuthenticatedUser user) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        SqlResult result;
        if (user.role() == UserRole.ADMIN) {
            result = db.execute(SqlStatement.of("""
                    SELECT id, restaurant_id, assigned_rider_id, status, total_cents, currency,
                           delivery_address, created_at, updated_at
                    FROM orders
                    ORDER BY created_at DESC
                    LIMIT 100
                    """));
        } else if (user.role() == UserRole.RIDER && user.riderId() != null) {
            result = db.execute(SqlStatement.of("""
                    SELECT id, restaurant_id, assigned_rider_id, status, total_cents, currency,
                           delivery_address, created_at, updated_at
                    FROM orders
                    WHERE assigned_rider_id = ?
                    ORDER BY created_at DESC
                    LIMIT 100
                    """, SqlParameter.text(user.riderId())));
        } else {
            String customerId = user.customerId() != null ? user.customerId() : user.userId();
            result = db.execute(SqlStatement.of("""
                    SELECT id, restaurant_id, assigned_rider_id, status, total_cents, currency,
                           delivery_address, created_at, updated_at
                    FROM orders
                    WHERE customer_id = ?
                    ORDER BY created_at DESC
                    LIMIT 100
                    """, SqlParameter.text(customerId)));
        }
        return result.rows().stream().map(OrderController::mapSummary).toList();
    }

    @GetMapping("/{orderId}")
    public OrderDetailResponse getOrder(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String orderId
    ) {
        OrderRecord order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        enforceOrderAccess(user, order);
        PaymentRecord payment = paymentRepository.findByOrderId(orderId).orElse(null);
        List<OrderStatusHistoryRecord> history = historyRepository.findByOrderId(orderId);
        return new OrderDetailResponse(order, payment, history);
    }

    @GetMapping(value = "/{orderId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamOrderUpdates(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String orderId
    ) {
        OrderRecord order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        enforceOrderAccess(user, order);
        return eventHub.subscribe(orderId);
    }

    private void enforceOrderAccess(AuthenticatedUser user, OrderRecord order) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (user.role() == UserRole.ADMIN) {
            return;
        }
        if (user.role() == UserRole.CUSTOMER
                && order.customerId().equals(user.customerId() != null ? user.customerId() : user.userId())) {
            return;
        }
        if (user.role() == UserRole.RESTAURANT
                && user.restaurantId() != null
                && user.restaurantId().equals(order.restaurantId())) {
            return;
        }
        if (user.role() == UserRole.RIDER && user.riderId() != null && user.riderId().equals(order.assignedRiderId())) {
            return;
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not authorized to access this order");
    }

    private static OrderSummary mapSummary(SqlRow row) {
        return new OrderSummary(
                row.getString("id"),
                row.getString("restaurant_id"),
                row.getString("assigned_rider_id"),
                OrderStatus.valueOf(row.getString("status")),
                row.getLong("total_cents"),
                row.getString("currency"),
                row.getString("delivery_address"),
                Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("updated_at"))
        );
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public record OrderItemRequest(@NotBlank String menuItemId, @Min(1) int quantity) {}

    public record CreateOrderRequest(
            @NotBlank String restaurantId,
            @NotBlank String deliveryAddress,
            String offerCode,
            @NotEmpty @Valid List<OrderItemRequest> items
    ) {}

    public record OrderCreatedResponse(
            String orderId,
            String paymentId,
            OrderStatus status,
            long subtotalCents,
            long discountCents,
            long totalCents,
            String currency,
            String appliedOfferCode,
            Instant createdAt
    ) {}

    public record OrderSummary(
            String id,
            String restaurantId,
            String assignedRiderId,
            OrderStatus status,
            long totalCents,
            String currency,
            String deliveryAddress,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record OrderDetailResponse(
            OrderRecord order,
            PaymentRecord payment,
            List<OrderStatusHistoryRecord> history
    ) {}
}
