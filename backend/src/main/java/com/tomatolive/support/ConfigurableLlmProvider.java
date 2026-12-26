
package com.tomatolive.support;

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

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ConfigurableLlmProvider implements LLMProvider {

    private final String provider;
    private final String baseUrl;
    private final String model;
    private final String apiKey;
    private final Duration timeout;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public ConfigurableLlmProvider(
            @Value("${tomato.llm.provider:openai-compatible}") String provider,
            @Value("${tomato.llm.base-url:https://api.openai.com/v1}") String baseUrl,
            @Value("${tomato.llm.model:gpt-4o-mini}") String model,
            @Value("${tomato.llm.api-key:}") String apiKey,
            @Value("${tomato.llm.timeout-ms:20000}") long timeoutMs,
            ObjectMapper objectMapper
    ) {
        this.provider = provider == null
                ? "openai-compatible"
                : provider.trim().toLowerCase(Locale.ROOT);

        String trimmedUrl = baseUrl == null ? "" : baseUrl.trim();

        this.baseUrl = trimmedUrl.endsWith("/")
                ? trimmedUrl.substring(0, trimmedUrl.length() - 1)
                : trimmedUrl;

        this.model = model == null ? "" : model.trim();
        this.apiKey = apiKey == null ? "" : apiKey.trim();

        this.timeout = Duration.ofMillis(Math.max(1000L, timeoutMs));
        this.objectMapper = objectMapper;

        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(this.timeout)
                .build();
    }

    @Override
    public String providerName() {
        return provider;
    }

    @Override
    public boolean isConfigured() {
        if (baseUrl.isBlank() || model.isBlank()) {
            return false;
        }

        return "ollama".equals(provider) || !apiKey.isBlank();
    }

    @Override
    public ProviderResponse generateWithTools(
            String systemPrompt,
            String userQuestion,
            String targetOrderId,
            AuthenticatedUser caller,
            SupportToolRegistry toolRegistry
    ) {
        if (!isConfigured()) {
            throw new ProviderUnavailableException(
                    "LLM provider '" + provider + "' is not configured"
            );
        }

        try {
            List<ToolCallRecord> executed = new ArrayList<>();

            ArrayNode messages = objectMapper.createArrayNode();

            messages.addObject()
                    .put("role", "system")
                    .put("content", systemPrompt);

            String userContent;

            if (targetOrderId == null || targetOrderId.isBlank()) {
                userContent = """
                        No active order is selected.
                        Answer general Tomato Live, food, menu and customer support
                        questions using your available knowledge.
                        Do not claim to have checked an order or payment.
                        Question: %s
                        """.formatted(userQuestion);
            } else {
                userContent = """
                        Active orderId: %s
                        Question: %s
                        """.formatted(targetOrderId, userQuestion);
            }

            messages.addObject()
                    .put("role", "user")
                    .put("content", userContent);

            /*
             * General questions:
             * Do not expose order tools when there is no active order.
             *
             * Order questions:
             * Provide tools so the model can request verified order data.
             */
            List<Map<String, Object>> availableTools = null;

            if (targetOrderId != null && !targetOrderId.isBlank()) {
                availableTools = toolRegistry.definitions();
            }

            JsonNode first = postCompletions(messages, availableTools);

            JsonNode assistantMsg = first
                    .path("choices")
                    .path(0)
                    .path("message");

            if (assistantMsg.isMissingNode() || assistantMsg.isNull()) {
                throw new ProviderUnavailableException(
                        "LLM provider returned an empty response"
                );
            }

            JsonNode toolCalls = assistantMsg.path("tool_calls");

            /*
             * Execute order tools only when an authenticated order
             * has already been resolved.
             */
            if (toolCalls.isArray() && !toolCalls.isEmpty()) {

                if (targetOrderId == null || targetOrderId.isBlank()) {
                    throw new ProviderUnavailableException(
                            "Order tools cannot execute without an active order"
                    );
                }

                messages.add(assistantMsg);

                for (JsonNode tc : toolCalls) {

                    String callId = tc.path("id").asText("call");

                    String fnName = tc
                            .path("function")
                            .path("name")
                            .asText("");

                    if (fnName.isBlank()) {
                        throw new ProviderUnavailableException(
                                "LLM requested an invalid tool"
                        );
                    }

                    /*
                     * Never trust the orderId supplied by the model.
                     * Pin every order tool call to the authenticated,
                     * previously verified order.
                     */
                    String pinnedArgs = objectMapper.writeValueAsString(
                            Map.of("orderId", targetOrderId)
                    );

                    Map<String, Object> result = toolRegistry.invoke(
                            fnName,
                            pinnedArgs,
                            caller
                    );

                    executed.add(new ToolCallRecord(fnName, result));

                    ObjectNode toolMsg = messages.addObject();

                    toolMsg.put("role", "tool");
                    toolMsg.put("tool_call_id", callId);
                    toolMsg.put(
                            "content",
                            objectMapper.writeValueAsString(result)
                    );
                }

                JsonNode second = postCompletions(messages, null);

                String answer = second
                        .path("choices")
                        .path(0)
                        .path("message")
                        .path("content")
                        .asText("")
                        .trim();

                if (answer.isBlank()) {
                    throw new ProviderUnavailableException(
                            "LLM provider returned an empty final answer"
                    );
                }

                return new ProviderResponse(
                        provider,
                        answer,
                        executed
                );
            }

            String directAnswer = assistantMsg
                    .path("content")
                    .asText("")
                    .trim();

            if (directAnswer.isBlank()) {
                throw new ProviderUnavailableException(
                        "LLM provider returned an empty answer"
                );
            }

            return new ProviderResponse(
                    provider,
                    directAnswer,
                    executed
            );

        } catch (ProviderUnavailableException ex) {
            throw ex;

        } catch (Exception ex) {
            throw new ProviderUnavailableException(
                    "LLM provider '" + provider + "' request failed",
                    ex
            );
        }
    }

    private JsonNode postCompletions(
            ArrayNode messages,
            List<Map<String, Object>> tools
    ) throws Exception {

        ObjectNode payload = objectMapper.createObjectNode();

        payload.put("model", model);
        payload.set("messages", messages);

        if (tools != null && !tools.isEmpty()) {
            payload.set(
                    "tools",
                    objectMapper.valueToTree(tools)
            );

            payload.put("tool_choice", "auto");
        }

        HttpRequest.Builder reqBuilder = HttpRequest
                .newBuilder(URI.create(baseUrl + "/chat/completions"))
                .timeout(timeout)
                .header("Content-Type", "application/json");

        if (!apiKey.isBlank()) {
            reqBuilder.header(
                    "Authorization",
                    "Bearer " + apiKey
            );
        }

        HttpRequest request = reqBuilder
                .POST(
                        HttpRequest.BodyPublishers.ofString(
                                objectMapper.writeValueAsString(payload),
                                StandardCharsets.UTF_8
                        )
                )
                .build();

        HttpResponse<String> response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofString(
                        StandardCharsets.UTF_8
                )
        );

        if (response.statusCode() < 200
                || response.statusCode() >= 300) {

            throw new ProviderUnavailableException(
                    "LLM provider returned HTTP "
                            + response.statusCode()
            );
        }

        return objectMapper.readTree(response.body());
    }
}
