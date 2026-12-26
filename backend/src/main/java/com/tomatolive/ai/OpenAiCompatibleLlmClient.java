package com.tomatolive.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tomatolive.security.AuthenticatedUser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Provider-independent OpenAI-compatible HTTP tool-calling client.
 * When LLM_API_KEY is not configured, falls back cleanly to deterministic tool routing
 * against real backend repositories so no responses or data are ever fabricated.
 */
@Service
public class OpenAiCompatibleLlmClient implements LlmClient {

    private static final Pattern PRICE_PATTERN = Pattern.compile("\\$?(\\d{1,3}(?:\\.\\d{1,2})?)");
    private static final Pattern OFFER_CODE_PATTERN = Pattern.compile("\\b([A-Z]{3,12}\\d{0,4})\\b");

    private final String provider;
    private final String baseUrl;
    private final String model;
    private final String apiKey;
    private final Duration timeout;
    private final TomatoToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiCompatibleLlmClient(
            @Value("${tomato.llm.provider:openai-compatible}") String provider,
            @Value("${tomato.llm.base-url:https://api.openai.com/v1}") String baseUrl,
            @Value("${tomato.llm.model:gpt-4o-mini}") String model,
            @Value("${tomato.llm.api-key:}") String apiKey,
            @Value("${tomato.llm.timeout-ms:12000}") long timeoutMs,
            TomatoToolRegistry toolRegistry,
            ObjectMapper objectMapper
    ) {
        this.provider = provider;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.model = model;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.timeout = Duration.ofMillis(timeoutMs);
        this.toolRegistry = toolRegistry;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    @Override
    public String providerName() {
        return apiKey.isBlank() ? "deterministic-tool-router" : provider;
    }

    @Override
    public AssistantReply chatWithTools(String userMessage, AuthenticatedUser caller) {
        if (apiKey.isBlank()) {
            return runDeterministicToolRouting(userMessage, caller);
        }
        try {
            return runOpenAiCompatibleLoop(userMessage, caller);
        } catch (Exception ex) {
            // Safe degradation to real tool execution without leaking secrets
            return runDeterministicToolRouting(userMessage, caller);
        }
    }

    private AssistantReply runOpenAiCompatibleLoop(String userMessage, AuthenticatedUser caller) throws Exception {
        List<ToolInvocation> executed = new ArrayList<>();
        ArrayNode messages = objectMapper.createArrayNode();
        messages.addObject()
                .put("role", "system")
                .put("content", "You are the Tomato Live ordering assistant. Always ground answers in tool outputs.");
        messages.addObject()
                .put("role", "user")
                .put("content", userMessage);

        JsonNode first = callCompletions(messages, true);
        JsonNode choiceMsg = first.path("choices").path(0).path("message");
        JsonNode toolCalls = choiceMsg.path("tool_calls");

        if (toolCalls.isArray() && !toolCalls.isEmpty()) {
            messages.add(choiceMsg);
            for (JsonNode tc : toolCalls) {
                String callId = tc.path("id").asText();
                String fnName = tc.path("function").path("name").asText();
                String fnArgs = tc.path("function").path("arguments").asText("{}");
                Object result = toolRegistry.invoke(fnName, fnArgs, caller);
                executed.add(new ToolInvocation(fnName, result));

                ObjectNode toolMsg = messages.addObject();
                toolMsg.put("role", "tool");
                toolMsg.put("tool_call_id", callId);
                toolMsg.put("content", objectMapper.writeValueAsString(result));
            }
            JsonNode second = callCompletions(messages, false);
            String finalContent = second.path("choices").path(0).path("message").path("content").asText("");
            return new AssistantReply(providerName(), finalContent, executed);
        }

        return new AssistantReply(providerName(), choiceMsg.path("content").asText(""), executed);
    }

    private JsonNode callCompletions(ArrayNode messages, boolean includeTools) throws Exception {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", model);
        body.set("messages", messages);
        if (includeTools) {
            body.set("tools", objectMapper.valueToTree(toolRegistry.toolDefinitions()));
            body.put("tool_choice", "auto");
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("LLM provider returned HTTP " + resp.statusCode());
        }
        return objectMapper.readTree(resp.body());
    }

    private AssistantReply runDeterministicToolRouting(String userMessage, AuthenticatedUser caller) {
        String lower = userMessage == null ? "" : userMessage.toLowerCase(Locale.ROOT);
        if (lower.contains("offer") || lower.contains("promo") || lower.contains("coupon") || lower.contains("discount")) {
            Matcher m = OFFER_CODE_PATTERN.matcher(userMessage == null ? "" : userMessage);
            if (lower.contains("apply") || lower.contains("check")) {
                while (m.find()) {
                    String candidate = m.group(1);
                    if (candidate.matches(".*\\d.*") || candidate.length() >= 5) {
                        Object res = toolRegistry.invoke("validate_offer",
                                toJson(Map.of("code", candidate, "subtotalCents", 2000)), caller);
                        return new AssistantReply(providerName(),
                                "Checked offer code " + candidate + " against a $20.00 sample subtotal.",
                                List.of(new ToolInvocation("validate_offer", res)));
                    }
                }
            }
            Object offers = toolRegistry.invoke("list_active_offers", "{}", caller);
            return new AssistantReply(providerName(),
                    "Here are the currently active Tomato Live offers.",
                    List.of(new ToolInvocation("list_active_offers", offers)));
        }

        if (lower.contains("order") || lower.contains("track") || lower.contains("status") || lower.contains("history")) {
            Object orders = toolRegistry.invoke("get_my_recent_orders", "{}", caller);
            return new AssistantReply(providerName(),
                    "Here are your most recent orders from Turso.",
                    List.of(new ToolInvocation("get_my_recent_orders", orders)));
        }

        boolean vegetarian = lower.contains("veg");
        Long maxPriceCents = null;
        Matcher priceMatcher = PRICE_PATTERN.matcher(lower);
        if (lower.contains("under") && priceMatcher.find()) {
            maxPriceCents = Math.round(Double.parseDouble(priceMatcher.group(1)) * 100.0);
        }
        ObjectNode args = objectMapper.createObjectNode();
        if (vegetarian) {
            args.put("vegetarian", true);
        }
        if (maxPriceCents != null) {
            args.put("maxPriceCents", maxPriceCents);
        }
        Object items = toolRegistry.invoke("search_menu_items", args.toString(), caller);
        return new AssistantReply(providerName(),
                "I searched available menu items matching your request.",
                List.of(new ToolInvocation("search_menu_items", items)));
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return "{}";
        }
    }
}
