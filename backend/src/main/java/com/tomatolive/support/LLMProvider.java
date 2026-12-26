package com.tomatolive.support;

import com.tomatolive.security.AuthenticatedUser;
import java.util.List;
import java.util.Map;

/**
 * Provider-independent LLM abstraction for customer support tool calling.
 * Supports local Ollama instances as well as configurable hosted OpenAI-compatible providers.
 */
public interface LLMProvider {

    String providerName();

    boolean isConfigured();

    ProviderResponse generateWithTools(
            String systemPrompt,
            String userQuestion,
            String targetOrderId,
            AuthenticatedUser caller,
            SupportToolRegistry toolRegistry
    );

    record ToolCallRecord(String toolName, Map<String, Object> result) {}

    record ProviderResponse(
            String provider,
            String answer,
            List<ToolCallRecord> toolCalls
    ) {}

    class ProviderUnavailableException extends RuntimeException {
        public ProviderUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }

        public ProviderUnavailableException(String message) {
            super(message);
        }
    }
}
