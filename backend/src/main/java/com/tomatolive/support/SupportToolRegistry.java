package com.tomatolive.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.security.AuthenticatedUser;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Controlled tool registry exposing an explicit allow-list of support functions.
 * Rejects unknown tools, malformed JSON, and missing required arguments safely.
 */
@Service
public class SupportToolRegistry {

    private final OrderSupportTools orderTools;
    private final RiderSupportTools riderTools;
    private final ObjectMapper objectMapper;

    public SupportToolRegistry(
            OrderSupportTools orderTools,
            RiderSupportTools riderTools,
            ObjectMapper objectMapper
    ) {
        this.orderTools = orderTools;
        this.riderTools = riderTools;
        this.objectMapper = objectMapper;
    }

    public List<Map<String, Object>> definitions() {
        return List.of(
                fn("getOrderStatus", "Get current status of an order owned by the authenticated user."),
                fn("getRiderLocation", "Get anonymized live rider coordinates and freshness for an order."),
                fn("calculateETA", "Calculate straight-line Haversine ETA in minutes for an order."),
                fn("getOrderTimeline", "Get full order_status_history timeline for an order."),
                fn("getDispatchHistory", "Get anonymized dispatch offer history (attempts, expirations, rejections)."),
                fn("getPaymentStatus", "Get payment status for an order."),
                fn("classifyDelayReason", "Classify the evidence-backed delay reason for an order.")
        );
    }

    public Map<String, Object> invoke(String toolName, String argsJson, AuthenticatedUser caller) {
        JsonNode args;
        try {
            args = (argsJson == null || argsJson.isBlank())
                    ? objectMapper.createObjectNode()
                    : objectMapper.readTree(argsJson);
        } catch (Exception ex) {
            return Map.of("error", "Invalid tool arguments JSON");
        }
        String orderId = args.path("orderId").asText("").trim();
        if (orderId.isEmpty() || orderId.length() > 120) {
            return Map.of("error", "Missing or invalid orderId argument");
        }

        return switch (toolName) {
            case "getOrderStatus" -> orderTools.getOrderStatus(orderId, caller);
            case "getRiderLocation" -> riderTools.getRiderLocation(orderId, caller);
            case "calculateETA" -> riderTools.calculateETA(orderId, caller);
            case "getOrderTimeline" -> orderTools.getOrderTimeline(orderId, caller);
            case "getDispatchHistory" -> orderTools.getDispatchHistory(orderId, caller);
            case "getPaymentStatus" -> orderTools.getPaymentStatus(orderId, caller);
            case "classifyDelayReason" -> orderTools.classifyDelayReason(orderId, caller);
            default -> Map.of("error", "Unsupported tool: " + toolName);
        };
    }

    private static Map<String, Object> fn(String name, String description) {
        return Map.of("type", "function", "function", Map.of(
                "name", name,
                "description", description,
                "parameters", Map.of(
                        "type", "object",
                        "required", List.of("orderId"),
                        "properties", Map.of("orderId", Map.of("type", "string"))
                )
        ));
    }
}
