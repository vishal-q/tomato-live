# Architecture Overview

This repository is structured as a multi-component monorepo:

- **`frontend/`**: React + TypeScript + Vite web application (proxies `/api/*` to the backend).
- **`backend/`**: Java 21 Spring Boot 3.4 Maven service using:
  - **Turso (hosted libSQL)** via an isolated `com.tomatolive.db.SqlDatabaseClient` port (`TursoHttpDatabaseClient` using the official Hrana-over-HTTP `POST /v2/pipeline` API)
  - **Redis GEO** (`com.tomatolive.geo.RiderGeoLocationService`) for live rider GPS coordinates and nearest-rider radius searches
  - **RabbitMQ** (`com.tomatolive.dispatch.*`) for asynchronous order dispatch with dead-letter queue support
- **`infrastructure/`**: Local configuration files for Redis and RabbitMQ mounted via `docker-compose.yml`.
- **`simulator/`**: Standalone TypeScript CLI scaffold intended for future event/traffic generation.
- **`docs/`**: Architecture, Turso compatibility notes, and API contract documentation.

## Data Separation

| Concern | Store |
| --- | --- |
| Restaurants, menu items, customers, orders, order items | Turso (libSQL) |
| Rider profile, status, active order count, max capacity, optimistic version | Turso (libSQL) |
| Atomic order assignments & capacity reservations | Turso (libSQL) via `BEGIN IMMEDIATE` transaction |
| Idempotency keys & transactional dispatch outbox | Turso (libSQL) |
| High-frequency rider GPS coordinates & nearest-rider searches | **Redis GEO only** (never written to Turso) |
| Asynchronous dispatch events | RabbitMQ |
| Real-time order tracking & heartbeats | SSE (`/api/orders/{id}/track` + `/api/v1/orders/{id}/stream`) |
| Delay classification history (`order_delay_classifications`) | Turso (libSQL) |
| AI customer support orchestration | Provider-independent `LLMProvider` (Ollama / OpenAI-compatible) + `SupportToolRegistry` + deterministic fallback |
