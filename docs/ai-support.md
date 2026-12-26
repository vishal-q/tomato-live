# AI Customer Support (Phase 7)

Tomato Live provides grounded, ownership-enforced customer support via `POST /api/support/ask`.

## Architecture

- **Controller:** `SupportController` (`POST /api/support/ask`)
- **Orchestrator:** `SupportService`
- **Provider Interface:** `LLMProvider`
- **Default Provider:** `ConfigurableLlmProvider` supporting:
  - Local **Ollama** (`LLM_PROVIDER=ollama`, `LLM_BASE_URL=http://localhost:11434/v1`, `LLM_MODEL=llama3.1`, no API key required)
  - Any hosted **OpenAI-compatible** endpoint (`LLM_PROVIDER=openai-compatible`, `LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL`)
- **Tool Allow-list:** `SupportToolRegistry`

## Registered Support Tools

All tools validate JSON arguments and enforce caller ownership from the JWT `AuthenticatedUser` principal before reading data:

1. `getOrderStatus`
2. `getOrderTimeline`
3. `getDispatchHistory` (anonymized counts and timestamps only)
4. `getPaymentStatus`
5. `classifyDelayReason`
6. `getRiderLocation` (anonymized coordinates + freshness only)
7. `calculateETA` (straight-line Haversine estimate)

No unrestricted SQL access or private PII (phone, email, credentials, internal secrets) is ever exposed to the model.

## Security Controls

- **Principal-derived identity:** Caller customer ID always comes from JWT `AuthenticatedUser`; user-supplied IDs are never trusted.
- **Pre-tool ownership check:** Cross-customer requests return a neutral not-found response without invoking tools or the LLM.
- **Rate limiting:** Sliding-window per-user limiter (`SUPPORT_RATE_LIMIT_PER_MIN`, default `20/min`, HTTP `429`).
- **Input limit:** `SUPPORT_MAX_QUESTION_LENGTH` (default `500`).
- **Prompt-injection guard:** Rejects prompt override, SQL injection, system-prompt extraction, and cross-customer access attempts before calling tools or the LLM.

## Safe Fallback Mode

When `LLM_PROVIDER` is unconfigured or temporarily unreachable, `SupportService` degrades cleanly to verified deterministic tool-grounded answers and sets `llmGenerated: false` so the frontend transparently indicates fallback mode.
