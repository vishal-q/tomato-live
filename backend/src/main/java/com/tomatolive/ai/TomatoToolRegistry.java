package com.tomatolive.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.MenuItemRecord;
import com.tomatolive.domain.OfferRecord;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.geo.EtaCalculator;
import com.tomatolive.geo.RiderGeoLocationService;
import com.tomatolive.repository.OfferRepository;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.security.AuthenticatedUser;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.data.geo.Point;
import org.springframework.stereotype.Service;

/**
 * Authorized backend tool registry invoked by the provider-independent LLM orchestrator.
 * Every tool call enforces caller ownership and reads/writes only through real repositories.
 */
@Service
public class TomatoToolRegistry {

    private final RestaurantRepository restaurantRepository;
    private final OfferRepository offerRepository;
    private final OrderRepository orderRepository;
    private final RiderGeoLocationService geoService;
    private final EtaCalculator etaCalculator;
    private final SqlDatabaseClient db;
    private final ObjectMapper objectMapper;

    public TomatoToolRegistry(
            RestaurantRepository restaurantRepository,
            OfferRepository offerRepository,
            OrderRepository orderRepository,
            RiderGeoLocationService geoService,
            EtaCalculator etaCalculator,
            SqlDatabaseClient db,
            ObjectMapper objectMapper
    ) {
        this.restaurantRepository = restaurantRepository;
        this.offerRepository = offerRepository;
        this.orderRepository = orderRepository;
        this.geoService = geoService;
        this.etaCalculator = etaCalculator;
        this.db = db;
        this.objectMapper = objectMapper;
    }

    public List<Map<String, Object>> toolDefinitions() {
        return List.of(
                Map.of("type", "function", "function", Map.of(
                        "name", "search_menu_items",
                        "description", "Search available menu items by keyword, vegetarian flag, and maximum price in cents.",
                        "parameters", Map.of(
                                "type", "object",
                                "properties", Map.of(
                                        "query", Map.of("type", "string"),
                                        "vegetarian", Map.of("type", "boolean"),
                                        "maxPriceCents", Map.of("type", "integer")
                                )
                        )
                )),
                Map.of("type", "function", "function", Map.of(
                        "name", "list_active_offers",
                        "description", "List currently active promotional offer codes.",
                        "parameters", Map.of("type", "object", "properties", Map.of())
                )),
                Map.of("type", "function", "function", Map.of(
                        "name", "validate_offer",
                        "description", "Check whether an offer code applies to a subtotal in cents.",
                        "parameters", Map.of(
                                "type", "object",
                                "required", List.of("code", "subtotalCents"),
                                "properties", Map.of(
                                        "code", Map.of("type", "string"),
                                        "subtotalCents", Map.of("type", "integer")
                                )
                        )
                )),
                Map.of("type", "function", "function", Map.of(
                        "name", "get_my_recent_orders",
                        "description", "List the authenticated user's most recent orders.",
                        "parameters", Map.of("type", "object", "properties", Map.of())
                )),
                Map.of("type", "function", "function", Map.of(
                        "name", "get_order_status",
                        "description", "Look up status details for one order owned by the authenticated user.",
                        "parameters", Map.of(
                                "type", "object",
                                "required", List.of("orderId"),
                                "properties", Map.of("orderId", Map.of("type", "string"))
                        )
                )),
                Map.of("type", "function", "function", Map.of(
                        "name", "get_order_eta",
                        "description", "Compute live distance and ETA in minutes for an order using Redis GEO rider coordinates.",
                        "parameters", Map.of(
                                "type", "object",
                                "required", List.of("orderId"),
                                "properties", Map.of("orderId", Map.of("type", "string"))
                        )
                ))
        );
    }

    public Object invoke(String toolName, String argsJson, AuthenticatedUser caller) {
        JsonNode args;
        try {
            args = (argsJson == null || argsJson.isBlank())
                    ? objectMapper.createObjectNode()
                    : objectMapper.readTree(argsJson);
        } catch (Exception ex) {
            return Map.of("error", "Invalid tool arguments JSON");
        }

        return switch (toolName) {
            case "search_menu_items" -> {
                String query = args.hasNonNull("query") ? args.get("query").asText() : null;
                Boolean vegetarian = args.hasNonNull("vegetarian") ? args.get("vegetarian").asBoolean() : null;
                Long maxPrice = args.hasNonNull("maxPriceCents") ? args.get("maxPriceCents").asLong() : null;
                List<MenuItemRecord> items = restaurantRepository.searchMenuItems(query, vegetarian, maxPrice);
                yield Map.of("count", items.size(), "items", items);
            }
            case "list_active_offers" -> {
                List<OfferRecord> offers = offerRepository.findActive(Instant.now());
                yield Map.of("count", offers.size(), "offers", offers);
            }
            case "validate_offer" -> {
                String code = args.path("code").asText("");
                long subtotal = args.path("subtotalCents").asLong(0L);
                yield offerRepository.findByCode(code)
                        .map(offer -> {
                            long discount = offer.computeDiscountCents(subtotal, Instant.now());
                            return (Object) Map.of(
                                    "code", offer.code(),
                                    "applicable", discount > 0,
                                    "discountCents", discount,
                                    "finalTotalCents", Math.max(0L, subtotal - discount)
                            );
                        })
                        .orElse(Map.of("error", "Offer code not found", "code", code));
            }
            case "get_my_recent_orders" -> {
                String customerId = caller.customerId() != null ? caller.customerId() : caller.userId();
                SqlResult result = db.execute(SqlStatement.of("""
                        SELECT id, status, total_cents, currency, delivery_address, created_at
                        FROM orders
                        WHERE customer_id = ?
                        ORDER BY created_at DESC
                        LIMIT 5
                        """, SqlParameter.text(customerId)));
                yield Map.of("orders", result.rows().stream().map(r -> r.values()).toList());
            }
            case "get_order_status" -> {
                String orderId = args.path("orderId").asText("");
                String customerId = caller.customerId() != null ? caller.customerId() : caller.userId();
                yield orderRepository.findById(orderId)
                        .filter(o -> o.customerId().equals(customerId) || caller.role().name().equals("ADMIN"))
                        .map(o -> (Object) Map.of(
                                "orderId", o.id(),
                                "status", o.status().name(),
                                "assignedRiderId", o.assignedRiderId() == null ? "" : o.assignedRiderId(),
                                "totalCents", o.totalCents(),
                                "updatedAt", o.updatedAt().toString()
                        ))
                        .orElse(Map.of("error", "Order not found or not accessible"));
            }
            case "get_order_eta" -> {
                String orderId = args.path("orderId").asText("");
                String customerId = caller.customerId() != null ? caller.customerId() : caller.userId();
                yield orderRepository.findById(orderId)
                        .filter(o -> o.customerId().equals(customerId)
                                || (caller.restaurantId() != null && caller.restaurantId().equals(o.restaurantId()))
                                || (caller.riderId() != null && caller.riderId().equals(o.assignedRiderId()))
                                || caller.role().name().equals("ADMIN"))
                        .map(o -> {
                            if (o.assignedRiderId() == null) {
                                return (Object) Map.of(
                                        "orderId", o.id(),
                                        "status", o.status().name(),
                                        "etaAvailable", false,
                                        "message", "No rider assigned yet"
                                );
                            }
                            Optional<Point> pos = geoService.getRiderCoordinates(o.assignedRiderId());
                            Optional<RestaurantRecord> rest = restaurantRepository.findById(o.restaurantId());
                            if (pos.isEmpty() || rest.isEmpty()) {
                                return (Object) Map.of(
                                        "orderId", o.id(),
                                        "status", o.status().name(),
                                        "riderId", o.assignedRiderId(),
                                        "etaAvailable", false,
                                        "message", "Waiting for live rider GPS coordinates"
                                );
                            }
                            Point p = pos.get();
                            RestaurantRecord r = rest.get();
                            EtaCalculator.EtaEstimate est = etaCalculator.estimate(
                                    p.getY(), p.getX(), r.pickupLatitude(), r.pickupLongitude(), true);
                            return (Object) Map.of(
                                    "orderId", o.id(),
                                    "status", o.status().name(),
                                    "riderId", o.assignedRiderId(),
                                    "etaAvailable", true,
                                    "distanceKm", est.distanceKm(),
                                    "etaMinutes", est.etaMinutes()
                            );
                        })
                        .orElse(Map.of("error", "Order not found or not accessible"));
            }
            default -> Map.of("error", "Unknown tool: " + toolName);
        };
    }
}
