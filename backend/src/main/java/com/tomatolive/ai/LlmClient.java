package com.tomatolive.ai;

import com.tomatolive.security.AuthenticatedUser;
import java.util.List;

/**
 * Provider-independent LLM tool-calling port.
 * Implementations can target any OpenAI-compatible, Gemini, Anthropic, or local endpoint.
 */
public interface LlmClient {

    String providerName();

    AssistantReply chatWithTools(String userMessage, AuthenticatedUser caller);

    record ToolInvocation(String toolName, Object result) {}

    record AssistantReply(
            String provider,
            String reply,
            List<ToolInvocation> toolCalls
    ) {}
}
