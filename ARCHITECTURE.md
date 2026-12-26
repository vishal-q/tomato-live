
# TOMATO LIVE
## System Architecture & Technical Design Document

**Project:** Tomato Live  
**Category:** Full-Stack Real-Time Food Delivery Platform  
**Architecture Style:** Modular Backend + Event-Driven Asynchronous Processing  
**Backend:** Java 21, Spring Boot 3.4.2  
**Frontend:** React, TypeScript, Vite  
**Database:** Turso (libSQL)  
**Repository:** https://github.com/vishal-q/tomato-live  
**Live Application:** https://tomato-live-jade.vercel.app/

---

# 1. Executive Summary

Tomato Live is a real-time food ordering and delivery management platform designed to connect customers, restaurants, delivery riders, and administrators through a unified application.

The system manages the complete order lifecycle, including customer authentication, restaurant operations, order processing, payment verification, rider assignment, and live delivery tracking.

The platform uses a Java Spring Boot backend supported by Turso for persistent relational data, Redis for high-frequency geospatial operations, and RabbitMQ for asynchronous dispatch processing.

Real-time communication is implemented through Server-Sent Events (SSE), while the AI support module uses a provider-independent language model integration with authorized read-only application tools.

The primary architectural objective is to maintain clear separation between transactional data, high-frequency location updates, asynchronous background processing, and user-facing real-time communication.

# 2. Design Goals

The architecture is designed around the following goals:

- **Separation of responsibilities:** Each component has a clearly defined purpose.
- **Reliable order processing:** Validate order operations and maintain consistent state transitions.
- **Efficient rider discovery:** Use geospatial indexing instead of repeatedly querying persistent storage for GPS coordinates.
- **Asynchronous dispatch:** Keep rider assignment processing separate from the initial customer order request.
- **Real-time visibility:** Deliver order status and rider location updates to authorized users.
- **Security by design:** Enforce authentication, role-based permissions, resource ownership, and webhook verification.
- **Extensibility:** Keep the AI integration independent of a particular model provider.
- **Operational clarity:** Use environment-based configuration and containerized deployment.

# 3. Technology Stack

| Layer | Technology | Responsibility |
|---|---|---|
| Frontend | React | User interface |
| Language | TypeScript | Type-safe frontend development |
| Build Tool | Vite | Frontend development and production builds |
| UI Styling | Tailwind CSS v4 | Responsive interface styling |
| Client Data | TanStack Query | Server-state management |
| Maps | Leaflet | Map and rider location visualization |
| Backend | Java 21 | Application runtime |
| Framework | Spring Boot 3.4.2 | REST APIs and business logic |
| Build System | Maven | Backend dependency and build management |
| Database | Turso / libSQL | Persistent relational records |
| Geospatial Cache | Redis 7 GEO | Rider locations and proximity searches |
| Message Broker | RabbitMQ 3.13 | Asynchronous dispatch |
| Authentication | Spring Security + JWT | Identity and authorization |
| Password Security | BCrypt | Password hashing |
| Real-Time | Server-Sent Events | Order and tracking updates |
| AI Integration | Provider-independent LLM client | AI-assisted customer support |
| API Documentation | OpenAPI / Swagger | API discovery and testing |
| Containerization | Docker / Docker Compose | Service packaging and orchestration |
| Frontend Hosting | Vercel | Web application deployment |
| Backend Hosting | Render | Spring Boot service deployment |

# 4. High-Level System Architecture

```mermaid
flowchart TB
    subgraph USERS["Application Users"]
        C[Customer]
        R[Restaurant]
        D[Delivery Rider]
        A[Administrator]
    end

    subgraph FRONTEND["Frontend Layer"]
        UI[React + TypeScript + Vite]
        MAP[Leaflet Map]
        STATE[TanStack Query]
    end

    subgraph BACKEND["Backend Layer - Spring Boot"]
        API[REST API Layer]
        SEC[Security and JWT]
        ORDER[Order Management]
        DISPATCH[Dispatch Engine]
        TRACK[Live Tracking and ETA]
        SUPPORT[AI Support]
        PAYMENT[Payment Verification]
    end

    subgraph DATA["Infrastructure and Data Layer"]
        TURSO[(Turso / libSQL)]
        REDIS[(Redis GEO)]
        MQ[(RabbitMQ)]
        LLM[LLM Provider]
    end

    C --> UI
    R --> UI
    D --> UI
    A --> UI

    UI --> API
    UI --> MAP
    UI --> STATE

    API --> SEC
    API --> ORDER
    API --> PAYMENT
    API --> SUPPORT

    ORDER --> TURSO
    PAYMENT --> TURSO
    ORDER --> DISPATCH

    DISPATCH --> REDIS
    DISPATCH --> MQ
    DISPATCH --> TURSO

    TRACK --> REDIS
    TRACK --> TURSO
    TRACK --> UI

    SUPPORT --> LLM
    SUPPORT --> TURSO
```

The frontend communicates with the backend through HTTP REST APIs and SSE connections. The backend coordinates persistent storage, geospatial operations, asynchronous dispatch, and AI support.

# 5. Application Components

## 5.1 Frontend Architecture

The frontend is developed using React and TypeScript with Vite as the build tool.

It provides role-oriented workflows for:

- Customers
- Restaurants
- Delivery riders
- Administrators

### Main responsibilities

- User registration and authentication.
- Restaurant and menu browsing.
- Cart management and order creation.
- Restaurant order processing.
- Rider offers and delivery operations.
- Live order tracking and map visualization.
- AI-assisted customer support.
- Displaying real-time application updates.

TanStack Query manages server-state interactions, while Leaflet provides map-based visualization.

The frontend communicates with the backend using the configured API base URL.

## 5.2 Backend Architecture

The backend is implemented as a modular Java Spring Boot application.

Its internal packages separate business responsibilities into domains such as:

- Authentication and security
- Administration
- AI support
- Catalog and restaurant operations
- Database access
- Dispatch and rider assignment
- Geospatial operations
- Order management
- Payments
- Rider management
- Server-Sent Events
- Support and health monitoring

### Backend responsibilities

1. Validate incoming API requests.
2. Authenticate users and enforce permissions.
3. Execute application business rules.
4. Maintain order and delivery state.
5. Coordinate database transactions.
6. Publish asynchronous dispatch events.
7. Stream authorized real-time updates.
8. Integrate external AI providers.

The backend is the central authority for business rules and order state. The frontend does not independently determine order totals, rider assignment, or authorization decisions.

# 6. Data Architecture

Tomato Live separates persistent transactional records from frequently changing geospatial data and asynchronous messaging.

## 6.1 Turso / libSQL

Turso is the primary relational persistence layer.

It stores application records such as:

- Customers and user accounts
- Restaurant profiles
- Menu items
- Rider profiles and availability
- Orders and order items
- Payment and webhook records
- Delivery offers
- Order status history
- Idempotency records
- Transactional dispatch outbox entries
- Delay classification history

Database communication is isolated behind the application's `SqlDatabaseClient` abstraction.

The hosted implementation uses `TursoHttpDatabaseClient` and the Turso Hrana HTTP pipeline API.

This separation keeps database-specific communication outside the main business modules.

## 6.2 Redis GEO

Redis handles high-frequency rider location operations.

Its responsibilities include:

- Storing current rider coordinates.
- Performing proximity and radius searches.
- Maintaining rider heartbeat information.
- Supporting rider availability checks.
- Helping the dispatch engine identify nearby riders.

Important Redis keys:

| Key | Purpose |
|---|---|
| `tomato:riders:locations` | Rider geospatial coordinates |
| `tomato:riders:last_seen` | Rider heartbeat timestamps |

A scheduled offline detection process marks riders offline after the configured heartbeat threshold.

High-frequency GPS coordinates are kept in Redis rather than continuously written to Turso.

## 6.3 RabbitMQ

RabbitMQ provides asynchronous communication for dispatch-related operations.

The messaging architecture includes:

- Durable dispatch exchange.
- Dispatch request queue.
- Retry queue with configurable expiry.
- Dead-letter exchange.
- Dead-letter queue.
- Consumer acknowledgement and retry handling.

The objective is to prevent dispatch processing from unnecessarily blocking the customer-facing order request.

# 7. Order Lifecycle and Business Workflow

An order moves through controlled business states.

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> CONFIRMED
    CONFIRMED --> PREPARING
    PREPARING --> READY
    READY --> OUT_FOR_DELIVERY
    OUT_FOR_DELIVERY --> DELIVERED

    CREATED --> CANCELLED
    CONFIRMED --> CANCELLED
    PREPARING --> CANCELLED
    CANCELLED --> [*]
    DELIVERED --> [*]
```

### Order processing sequence

1. Customer submits an order.
2. Backend validates the request and calculates the order total.
3. Idempotency protection prevents duplicate order creation.
4. The order and associated records are persisted.
5. Dispatch work is recorded for asynchronous processing.
6. The dispatch worker identifies eligible nearby riders.
7. Delivery offers are created and made available to riders.
8. An eligible rider accepts an offer.
9. Backend validates the offer and reserves rider capacity.
10. Order assignment and status updates are persisted.
11. The customer and restaurant receive relevant updates.
12. The rider's location is used for live delivery tracking.
13. The order reaches its final delivery state.

# 8. Asynchronous Dispatch Architecture

Dispatch is designed to operate independently of the initial order creation request.

### Dispatch workflow

```mermaid
sequenceDiagram
    participant Customer
    participant API as Spring Boot API
    participant DB as Turso
    participant Relay as Outbox Relay
    participant MQ as RabbitMQ
    participant Worker as Dispatch Worker
    participant Redis
    participant Rider

    Customer->>API: Place order
    API->>DB: Persist order and outbox event
    API-->>Customer: Order response

    Relay->>DB: Read pending outbox events
    Relay->>MQ: Publish dispatch event
    MQ->>Worker: Deliver event

    Worker->>Redis: Find nearby riders
    Worker->>DB: Create delivery offers
    Rider->>API: Accept offer
    API->>DB: Reserve capacity atomically
    API-->>Rider: Acceptance result
```

### Transactional outbox

The transactional outbox pattern connects order persistence with asynchronous dispatch publishing.

An event is first recorded in the database alongside the relevant business transaction.

A relay process subsequently publishes pending events to RabbitMQ.

This design reduces the risk of an order being saved without its corresponding dispatch event being recorded.

### Rider selection

The dispatch engine uses Redis GEO to identify nearby rider candidates.

Configurable dispatch parameters include:

- Search radius.
- Maximum number of candidates.
- Offer expiration duration.
- Retry policy.
- Maximum outbox processing attempts.

### Atomic rider capacity reservation

Rider capacity must be checked when an offer is accepted.

The backend uses conditional database updates and transaction protection to prevent concurrent requests from exceeding the rider's configured capacity.

This also protects against duplicate assignment and late acceptance races.

# 9. Real-Time Tracking Architecture

Live tracking uses Server-Sent Events (SSE).

The main tracking endpoint is:

`GET /api/orders/{id}/track`

The application also exposes a versioned stream endpoint:

`GET /api/v1/orders/{id}/stream`

### Tracking workflow

1. Rider sends location updates to the backend.
2. Backend validates the rider identity and request.
3. Current coordinates and heartbeat information are updated in Redis.
4. Tracking services process relevant order and location information.
5. The ETA engine calculates an estimated delivery time.
6. Authorized subscribers receive updates over SSE.
7. The frontend updates the delivery interface and map.

### ETA calculation

The ETA engine uses Haversine distance and configurable speed and delay parameters.

The estimated duration is based on straight-line geographical distance rather than a live road-routing or traffic service.

The implementation also uses stability controls to avoid unnecessary ETA changes.

### SSE benefits

- Server-to-client streaming.
- HTTP-based communication.
- Automatic browser reconnection support.
- Suitable for frequent order-status notifications.
- No need for continuous client polling.

# 10. Payment Architecture and Webhook Security

Payment processing includes a configurable mock provider for development and evaluation scenarios.

Production configuration disables mock payment processing by default.

### Webhook verification

Incoming payment webhooks use HMAC-SHA256 signature verification.

The verification process includes:

1. Reading the timestamp and signature headers.
2. Computing the expected HMAC signature using the configured secret.
3. Comparing signatures securely.
4. Enforcing the configured timestamp tolerance.
5. Preventing duplicate webhook processing.
6. Recording relevant webhook events.

The system uses durable event records to help protect against replay and duplicate processing.

# 11. Authentication and Security Architecture

Security is enforced primarily at the backend API layer.

### Authentication

- Spring Security.
- Stateless JWT authentication.
- HS256 token signing.
- BCrypt password hashing.
- Configurable token expiration.

### Authorization

The application supports four main roles:

| Role | Responsibility |
|---|---|
| CUSTOMER | Browse and place orders, view own order tracking |
| RESTAURANT | Manage restaurant-side order operations |
| RIDER | Receive offers, accept deliveries, update location |
| ADMIN | Administrative application operations |

Authorization includes role checks and resource ownership enforcement.

### Additional controls

- Exact-origin CORS configuration.
- HMAC-SHA256 payment webhook verification.
- Webhook replay tolerance.
- Idempotency-key validation.
- Input validation.
- Configurable support rate limiting.
- Restricted evaluator-only endpoints.
- Environment-based secret management.

Real credentials must be supplied through deployment environment variables and must never be committed to Git.

# 12. AI-Powered Customer Support

The support module is designed around a provider-independent LLM client.

It separates the application support workflow from the underlying model provider.

### Supported integration approach

- Ollama for local model execution.
- OpenAI-compatible API providers.
- Configurable model and endpoint.
- Configurable request timeout.
- Deterministic fallback responses.

### Support workflow

1. User submits a support question.
2. Backend validates the question and associated order access.
3. Authorized read-only tools retrieve relevant application information.
4. The LLM receives the permitted context.
5. A response is generated using available information.
6. If the model provider is unavailable, deterministic fallback logic can provide a response based on live application data.

The AI integration is intended to assist users without bypassing the backend's authentication and authorization rules.

# 13. API Architecture

The backend exposes REST endpoints for the main application workflows.

Representative API contracts include:

| Method | Endpoint | Responsibility |
|---|---|---|
| POST | `/api/orders` | Create an order |
| POST | `/api/orders/{id}/status` | Update order status |
| GET | `/api/orders/{id}` | Retrieve order details |
| GET | `/api/orders/{id}/track` | Subscribe to live tracking |
| POST | `/api/riders/{id}/location` | Ingest rider coordinates |
| POST | `/api/riders/{id}/offers/{offerId}/accept` | Accept delivery offer |
| POST | `/api/payments/webhook` | Process payment webhook |
| POST | `/api/support/ask` | Submit an AI support question |

Interactive API documentation:

- Swagger UI: `/docs`
- OpenAPI JSON: `/v3/api-docs`

# 14. Deployment Architecture

The application is structured for containerized deployment.

### Production components

| Component | Deployment |
|---|---|
| Frontend | Vercel |
| Backend | Docker-based Spring Boot service on Render |
| Relational Database | Hosted Turso |
| Geospatial Cache | Managed Redis |
| Message Broker | CloudAMQP / RabbitMQ |

### Deployment flow

```mermaid
flowchart TD
    DEV[Source Code]
    GIT[GitHub Repository]
    BUILD[Docker / Vite Build]
    FE[Vercel Frontend]
    BE[Render Backend]
    DB[Turso]
    CACHE[Redis]
    MQ[RabbitMQ]

    DEV --> GIT
    GIT --> BUILD
    BUILD --> FE
    BUILD --> BE

    BE --> DB
    BE --> CACHE
    BE --> MQ
    FE --> BE
```

### Configuration principles

- Production and development profiles are separated.
- Secrets are injected through environment variables.
- Backend configuration is externalized.
- CORS origins are explicitly configured.
- Production error responses avoid exposing stack traces.
- Graceful shutdown is configured.
- Health and readiness endpoints are available for monitoring.

# 15. Reliability and Failure Handling

The architecture includes several mechanisms intended to improve operational reliability.

| Area | Design Approach |
|---|---|
| Duplicate requests | Idempotency-key protection |
| Dispatch publishing | Transactional outbox |
| Message delivery | RabbitMQ acknowledgement and retry handling |
| Failed messages | Dead-letter queue |
| Rider capacity | Atomic conditional reservation |
| Rider availability | Heartbeat and offline detection |
| Payment events | HMAC verification and deduplication |
| AI provider failure | Deterministic fallback |
| Application shutdown | Graceful shutdown configuration |

These mechanisms reduce the impact of common failures, although production reliability must still be validated through integration testing and operational monitoring.

# 16. Repository Structure

```text
tomato-live/
│
├── backend/
│   ├── src/
│   │   └── main/
│   │       ├── java/com/tomatolive/
│   │       │   ├── admin/
│   │       │   ├── ai/
│   │       │   ├── auth/
│   │       │   ├── catalog/
│   │       │   ├── config/
│   │       │   ├── db/
│   │       │   ├── dispatch/
│   │       │   ├── domain/
│   │       │   ├── eval/
│   │       │   ├── geo/
│   │       │   ├── health/
│   │       │   ├── orders/
│   │       │   ├── payments/
│   │       │   ├── repository/
│   │       │   ├── restaurant/
│   │       │   ├── riders/
│   │       │   ├── security/
│   │       │   ├── sse/
│   │       │   └── support/
│   │       └── resources/
│   ├── Dockerfile
│   └── pom.xml
│
├── frontend/
│   ├── src/
│   ├── public/
│   ├── package.json
│   └── vite.config.ts
│
├── docs/
│   ├── architecture.md
│   ├── api-contract.md
│   ├── database-turso.md
│   ├── live-tracking.md
│   ├── security.md
│   ├── deployment.md
│   └── testing.md
│
├── infrastructure/
├── simulator/
├── docker-compose.yml
├── docker-compose.prod.yml
├── README.md
└── ARCHITECTURE.md
```

# 17. Testing and Validation

The project includes backend tests, frontend checks, and a standalone load simulation component.

### Backend

```bash
cd backend
mvn test
```

### Frontend

```bash
cd frontend
npm install
npm run typecheck
npm run build
```

### Simulator

```bash
cd simulator
npm run build
```

The simulator can generate concurrent order traffic against a running backend for performance and workflow evaluation.

Test execution results should be recorded separately from architectural design documentation.

# 18. Architectural Trade-offs and Future Improvements

### Current design trade-offs

**Turso / libSQL**

Provides hosted relational persistence through the HTTP pipeline API. Database transaction behavior and write throughput should be benchmarked under realistic workloads.

**Redis GEO**

Keeps high-frequency rider location operations separate from transactional records. This improves the separation of data responsibilities but introduces a dependency on Redis availability.

**RabbitMQ**

Enables asynchronous dispatch processing, but introduces operational requirements around broker connectivity, consumer recovery, retries, and message monitoring.

**Server-Sent Events**

Provides straightforward server-to-client updates. It is appropriate for tracking streams, while client-to-server updates continue to use REST APIs.

**Haversine ETA**

Provides a lightweight geographical estimate without requiring a live routing provider. It does not account for actual road networks or live traffic conditions.

### Future improvements

- Stronger integration and end-to-end testing.
- Better observability and structured logging.
- Improved message failure monitoring.
- More advanced delivery ETA calculations.
- Dispatch optimization based on operational data.
- Additional AI support capabilities.
- Performance testing under realistic concurrent workloads.
- Improved deployment resilience and automated recovery.

# 19. Engineering Principles

Tomato Live follows these core engineering principles:

1. Keep business logic on the backend.
2. Separate persistent transactional data from high-frequency location data.
3. Process dispatch events asynchronously.
4. Protect critical operations with idempotency and transaction controls.
5. Enforce authorization at the API and resource level.
6. Use real-time streaming only where it adds operational value.
7. Keep external AI providers replaceable.
8. Keep credentials outside source control.
9. Document limitations honestly.
10. Validate production behavior through repeatable tests.

---

## Conclusion

Tomato Live demonstrates an end-to-end real-time food delivery architecture combining transactional data management, geospatial rider discovery, asynchronous dispatch, secure order processing, live tracking, and AI-assisted customer support.

Its modular structure establishes a foundation for extending delivery operations while maintaining clear boundaries between the frontend, backend, data services, and messaging infrastructure.

**Repository:** https://github.com/vishal-q/tomato-live  
**Live Application:** https://tomato-live-jade.vercel.app/
