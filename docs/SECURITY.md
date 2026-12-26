# Security Architecture & Verification (Phase 9)

See also [`docs/security.md`](security.md) for the consolidated control checklist.

## Verified Protections (Code-Audited)

- **Authentication:** Stateless HS256 JWT (`jjwt` `0.12.6`) with BCrypt password hashing. Frontend stores tokens strictly in React memory (never `localStorage` or `sessionStorage`) and clears sessions automatically on HTTP `401`.
- **Role-Based Access Control:** `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN` enforced in `SecurityConfig` and controller ownership checks.
- **Evaluator Endpoint Isolation:** `POST /api/eval/actors` and `/api/v1/eval/**` are registered only when `ENABLE_EVAL_ENDPOINTS=true` (`false` by default in `application.yml`). Production deployments must keep `ENABLE_EVAL_ENDPOINTS=false`.
- **Secrets Management:** Source audit across `backend/src`, `frontend/src`, and `simulator/src` confirmed zero hardcoded API keys, JWT secrets, Turso tokens, or production webhook secrets.
  - Note: `.env.example` contains a clearly labeled local-evaluation example placeholder for `PAYMENT_WEBHOOK_SECRET`; replace it with a cryptographically random secret in production.
- **Payment Webhook Security:**
  - `POST /api/payments/webhook` reads raw `byte[]` before JSON parsing so whitespace/formatting tampering breaks HMAC-SHA256 verification.
  - Constant-time `MessageDigest.isEqual` check on `X-Signature: t=<unix>,v1=<hex>` over `<t>.<rawBody>`.
  - Configurable timestamp tolerance (`PAYMENT_WEBHOOK_TOLERANCE_SECONDS`, default `300s`).
  - `webhook_events` primary key deduplicates replayed events.
  - Orders cannot transition `PLACED → ACCEPTED` until payment is verified (`402 Payment Required`).
- **AI Customer Support Security:**
  - Customer identity derived strictly from `AuthenticatedUser` JWT principal.
  - Pre-tool ownership verification blocks cross-customer queries without calling tools or the LLM.
  - Explicit 7-tool allow-list (`SupportToolRegistry`) validates JSON and rejects unknown tools or oversized/missing `orderId`.
  - Prompt-injection and SQL-attempt guard blocks malicious instructions before tool/LLM invocation.
  - Per-user sliding-window rate limiter (`20 req/min`, HTTP `429`) and `500`-char question cap.
  - Logs avoid credentials, tokens, and PII.
- **CORS:** Restricted to explicit configured origins (`tomato.cors.allowed-origins`), never wildcard `*`.
- **OpenAPI Docs:** `/docs` and `/v3/api-docs` expose API schema metadata only (no secrets); consider restricting in private production environments if desired.
