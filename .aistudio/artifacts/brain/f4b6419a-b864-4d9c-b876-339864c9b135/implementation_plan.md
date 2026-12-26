# Tomato Live — Full Implementation Plan

Complete architecture and implementation plan for **Tomato Live** on the locked stack: **Java 21 + Spring Boot 3.x** (sole backend), **Turso (libSQL)**, **Redis GEO**, **RabbitMQ**, **Spring Security + JWT**, **SSE real-time tracking**, **provider-independent AI tool calling**, **React + TypeScript + Vite**, and **Docker**.

## User Review & Critical Decisions

> [!IMPORTANT]
> **Database Verification Limitation & Practical Solution:** Remote Turso (`libsql://`) does not yet have a mature, drop-in Spring Boot + HikariCP + Hibernate JDBC driver with reliable `setAutoCommit(false)` transaction support. This workspace already verified that `dbeaver-jdbc-libsql` 1.0.x lacks full transaction support, native Turso bindings require platform-specific native binaries, and `sqlite-jdbc` only handles local files. The plan keeps **Java 21 + Spring Boot + Turso** using Turso's official **Hrana-over-HTTP `/v2/pipeline`** protocol (Java 21 `HttpClient` + Jackson), already isolated behind an internal database client interface.

> [!WARNING]
> **Environment Verification Boundary:** This container only runs Node.js/Bun/npm — Java 21, Maven, Docker, Redis, and RabbitMQ are not installed here, and no live `TURSO_DATABASE_URL` / `TURSO_AUTH_TOKEN` secrets are provided yet. After implementation, live Maven compilation, unit tests, and Turso integration tests must be executed in a Java 21 + Maven / Docker environment using your credentials.

- **Confirmed Decision — Mandatory Stack:** Java 21 + Spring Boot 3.x is the only backend; Turso (libSQL) is the primary database; PostgreSQL, PostGIS, and Node.js backends are strictly excluded.
- **Confirmed Decision — Already Preserved Baseline:** The repository already has the Turso HTTP pipeline client, migration runner, initial libSQL schema (restaurants, menu items, customers, riders without GPS columns, orders, order items, assignments, capacity reservations, idempotency keys, and dispatch outbox), atomic order assignment/capacity/idempotency repositories, Redis GEO service, RabbitMQ exchange/queue/DLQ setup, and both health endpoints. All of these will be preserved and extended.
- **Open Confirmation — Environment Secrets:** `JWT_SECRET`, `TURSO_DATABASE_URL`, `TURSO_AUTH_TOKEN`, and `PAYMENT_WEBHOOK_SECRET` will be loaded exclusively from environment variables (with the requested `whsec_aiopen_r2_test` documented as a local test placeholder in `.env.example` rather than hardcoded in Java source).
- **Open Confirmation — Evaluation Endpoints Gate:** Evaluation/reset/simulation endpoints will only activate when `ENABLE_EVAL_ENDPOINTS=true` and will be strictly disabled otherwise.
- **Open Confirmation — AI Provider Default:** The AI assistant layer will define a provider-independent tool-calling interface supporting OpenAI-compatible HTTP endpoints (plus an optional deterministic rule-based tool fallback when no LLM API key is configured) so tool calling works reliably without locking to one vendor.

---

## 1. Overview & Core Concept

- **What It Does:** Tomato Live is an end-to-end real-time food ordering and delivery dispatch platform covering user authentication, restaurant browsing and menu discovery, promotional offers, cart/checkout with idempotency, HMAC-verified payment webhooks, asynchronous RabbitMQ rider dispatch, Redis GEO nearest-rider matching, concurrency-safe rider capacity reservation, live Server-Sent Events (SSE) order/rider tracking, order history, and a provider-independent AI ordering/support assistant using backend tool calling.
- **Target Audience / Persona:** Three primary personas operating through one cohesive interface: **Customers** (browse, apply offers, order, track live), **Riders** (toggle availability, stream GPS pings, accept/complete deliveries), and **Operations / Evaluators** (monitor active dispatches, inspect order lifecycle, run gated evaluation hooks).
- **Key Value:** Strong transactional guarantees on Turso (libSQL) paired with sub-millisecond Redis GEO tracking, reliable asynchronous RabbitMQ dispatch, and live SSE streaming — all behind swappable database and AI provider boundaries.

---

## 2. User Experience & Visual Design

- **Key User Flows:**
  1. **Sign In / Register:** Authenticate with email and password via Spring Security + JWT (customer, rider, or admin role). Session tokens remain in memory during active sessions with role-aware navigation.
  2. **Customer Ordering & Checkout:** Browse open restaurants, search/filter menu items, add items to cart, validate and apply an offer code, place an order with an idempotency key, and simulate or receive the signed payment webhook confirmation.
  3. **Live Order Tracking (SSE):** After payment confirmation, the order transitions to `PENDING_ASSIGNMENT`, publishes a RabbitMQ dispatch event, assigns the nearest available rider via Redis GEO + atomic Turso capacity reservation, and streams live status changes and rider coordinates to the customer over SSE with automatic reconnection.
  4. **Rider Console:** Go online/offline, publish GPS location updates to Redis GEO (never written to Turso), inspect assigned orders within capacity limits, and advance delivery states (`ASSIGNED` -> `PICKED_UP` -> `DELIVERED`) while automatically releasing rider capacity.
  5. **AI Tool-Calling Assistant:** A side drawer lets customers ask natural-language questions ("find vegetarian mains under $15", "check status of my latest order", "apply offer SAVE10") executed strictly through backend tool calls against real repositories and business rules.
  6. **Order History & Evaluation Tools:** Customers view past orders and payment statuses; when `ENABLE_EVAL_ENDPOINTS=true`, operators can trigger deterministic smoke checks and controlled scenario seeding.
- **Visual Identity & Theme:**
  - *Aesthetic Direction:* Crisp, utilitarian real-time operations aesthetic inspired by modern dispatch consoles and clean editorial food marketplaces — airy light surfaces with high-contrast live status accents.
  - *Color Palette & Mood:* Warm off-white canvas (`--background`), pure white elevated cards (`--surface`), deep charcoal ink (`--foreground`), ripe tomato-vermilion primary action accent (`--primary`), fresh herb-emerald for live/available states, amber for pending/in-transit states, and cool slate hairlines for structure.
  - *Typography & Hierarchy:* Clean geometric sans-serif for interface headings and body paired with tabular numerals for prices, ETAs, distances, and live coordinates. Tight, scannable density in dispatch/tracking panels and generous breathing room in restaurant discovery cards.
  - *Component Styling & Layout:* Responsive Tailwind CSS layout with a clean top bar (brand, role switcher/account status, AI drawer toggle), primary workspace split between discovery/checkout or live tracking map-list canvas, and right-aligned status timeline drawer.
- **Interactive Feedback & Motion:** Clear skeleton placeholders while fetching, inline validation errors before submission, subtle live pulse only for active SSE connections, optimistic rollback messaging on capacity/version conflicts, and concise toast confirmations on order/status transitions.

---

## 3. Key Product Decisions & Trade-Offs

- **Decision 1 — Turso HTTP `/v2/pipeline` Behind Isolated Repository Interfaces**
  - *Chosen Approach:* Retain and expand the verified Java 21 HTTP `/v2/pipeline` client with `BEGIN IMMEDIATE` interactive `baton` transactions and single-round-trip conditional batches, accessed exclusively through repository interfaces.
  - *Why:* Guarantees parameterized queries, `affectedRowCount()` checks for atomic assignment/capacity protection, and deterministic rollback without relying on incomplete JDBC wrappers or native binaries.
  - *Alternatives Considered:* `dbeaver-jdbc-libsql` (lacks reliable `setAutoCommit(false)`), native Rust bindings (platform-specific packaging risk), and `sqlite-jdbc` (local files only).
- **Decision 2 — Complete Separation of Transactional Data vs. Live GPS**
  - *Chosen Approach:* Turso stores users, restaurants, menus, offers, orders, payments, assignments, capacity reservations, idempotency keys, outbox events, and order history. Redis GEO exclusively stores high-frequency rider GPS coordinates and executes nearest-rider radius searches.
  - *Why:* Protects Turso from high-frequency write amplification while keeping Redis GEO searches fast and accurate.
- **Decision 3 — Spring Security + Stateless JWT with Role-Based Access**
  - *Chosen Approach:* Stateless JWT authentication signed with `JWT_SECRET`, BCrypt password hashing in Turso, and strict role checks (`CUSTOMER`, `RIDER`, `ADMIN`) across all protected endpoints.
  - *Why:* Aligns cleanly with containerized horizontal scaling, SSE token/header verification, and strict server-side authorization.
- **Decision 4 — Transactional Outbox + RabbitMQ Async Dispatch**
  - *Chosen Approach:* Order payment confirmation atomically marks the order `PENDING_ASSIGNMENT` and writes a `dispatch_events` row in Turso; a lightweight publisher forwards pending events to RabbitMQ with dead-letter queue retry handling.
  - *Why:* Prevents lost dispatches if the broker blips immediately after payment confirmation.
- **Decision 5 — Provider-Independent AI Tool Calling**
  - *Chosen Approach:* Define an internal `LlmClient` interface with registered typed tools (restaurant search, offer validation, order status lookup, ETA/order summary) using an OpenAI-compatible HTTP adapter configured via env vars, never hardcoding any vendor SDK or API key.
  - *Why:* Allows plugging in any compatible LLM provider via environment configuration while guaranteeing all actions execute through authorized backend services.
- **Decision 6 — Signature-Verified Payment Webhooks & Gated Evaluation APIs**
  - *Chosen Approach:* Verify HMAC-SHA256 webhook signatures using `PAYMENT_WEBHOOK_SECRET` with constant-time comparison and idempotency key deduplication; guard all evaluation/test endpoints with `ENABLE_EVAL_ENDPOINTS=true`.
  - *Why:* Ensures payment transitions cannot be forged and evaluation helpers cannot remain exposed in production profiles.

---

## 4. Technical Architecture & Data Strategy *(Technical Reference)*

- **Architecture & Component Diagram:**

```text
┌─────────────────────────────┐         REST + JWT + SSE          ┌──────────────────────────────────────┐
│  React + TypeScript + Vite  │ ────────────────────────────────► │    Java 21 + Spring Boot 3.x API     │
│  (Customer / Rider / Admin  │ ◄──────────────────────────────── │  Spring Security (JWT) + Validation  │
│   + AI Assistant Drawer)    │        Live SSE Event Stream      └──────────────────┬───────────────────┘
└─────────────────────────────┘                                                      │
                                      ┌──────────────────────────┬───────────────────┼──────────────────────┐
                                      ▼                          ▼                   ▼                      ▼
                        ┌──────────────────────────┐  ┌──────────────────┐  ┌────────────────┐  ┌────────────────────┐
                        │  Turso (Hosted libSQL)   │  │    Redis GEO     │  │    RabbitMQ    │  │  AI Tool-Calling   │
                        │  HTTP /v2/pipeline Client│  │  Live Rider GPS  │  │ Async Dispatch │  │  Provider Adapter  │
                        │  (Users, Menus, Offers,  │  │  & Radius Search │  │ + DLQ Retries  │  │ (Authorized Tools) │
                        │   Orders, Payments,      │  └──────────────────┘  └────────────────┘  └────────────────────┘
                        │   Assignments, Capacity, │                                 │
                        │   Idempotency, Outbox)   │                                 ▼
                        └──────────────────────────┘                    ┌─────────────────────────┐
                                                                        │ Dispatch Consumer Worker│
                                                                        │  Redis GEO -> Atomic TX │
                                                                        │  -> SSE Fan-out Publish │
                                                                        └─────────────────────────┘
```

- **Data Model & State (libSQL Migration Extensions):**
  - *Preserved Tables (from V001):* `restaurants`, `menu_items`, `customers`, `riders` (capacity/version only, no GPS columns), `orders`, `order_items`, `order_assignments`, `rider_capacity_reservations`, `idempotency_keys`, `dispatch_events`.
  - *New Additive Migration (V002):*
    - `users` (authentication credentials, BCrypt password hash, role `CUSTOMER`/`RIDER`/`ADMIN`, linked profile reference)
    - `offers` (promo code, discount type/value, minimum order cents, usage limit/count, active window, optimistic version)
    - `offer_redemptions` (unique per order/offer for atomic promo redemption tracking)
    - `payments` (order link, provider reference, amount cents, currency, status `PENDING`/`SUCCEEDED`/`FAILED`/`REFUNDED`, unique idempotency/webhook event key)
    - `order_status_history` (immutable audit trail of every state transition, actor role, and timestamp for customer order history & SSE replay)
- **Interactive Component & State Mapping:**
  - *Auth Flow:* Login/register form -> JWT issue/validation -> role-based view routing and in-memory auth token header injection; clear 401 expiry recovery back to sign-in.
  - *Discovery & Checkout Flow:* Restaurant filter & menu fetch -> client cart state -> server-side offer validation & preview -> idempotent order creation (with generated `Idempotency-Key` header) -> payment initiation/webhook status update.
  - *Dispatch & Tracking Flow:* RabbitMQ worker consumes dispatch event -> queries Redis GEO for nearest riders within radius -> iterates candidates using atomic Turso `BEGIN IMMEDIATE` transaction (rider capacity + order claim + reservation + assignment + status history) -> broadcasts updates via SSE hub (with `Last-Event-ID` history replay from `order_status_history`).
  - *Rider Flow:* Availability toggle updates Turso status -> GPS ping posts strictly to Redis GEO -> assigned order actions (`PICKED_UP`, `DELIVERED`) atomically update order state, record history, release rider capacity on completion, and publish SSE event.
  - *AI Assistant Flow:* Natural-language prompt -> backend tool-calling orchestrator -> executes only whitelisted, caller-authorized backend tools -> streams/returns grounded reply with structured action cards (e.g., matching menu items or order status).
- **Environment & Delivery Scope:**
  - Update environment templates, Spring profile configuration (`dev` default matching `SPRING_PROFILES_ACTIVE=dev`), and Docker Compose to wire `TURSO_DATABASE_URL`, `TURSO_AUTH_TOKEN`, `BACKEND_PORT=8080`, `SPRING_PROFILES_ACTIVE=dev`, `JWT_SECRET`, `PAYMENT_WEBHOOK_SECRET`, and `ENABLE_EVAL_ENDPOINTS=true`, plus optional provider-independent LLM settings.
  - Expand unit and gated live integration tests covering JWT auth, HMAC webhook verification, idempotent checkout, offer redemption concurrency, atomic order assignment/capacity release, SSE event streaming, and AI tool dispatch.
  - Document clearly in the project README and database notes every verification check runnable in a Java 21 + Maven + Docker environment and confirm zero PostgreSQL/PostGIS remnants.
