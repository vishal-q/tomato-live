# Tomato Live Backend

Java 21 + Spring Boot 3.4 + Maven service backed by:

- **Turso (hosted libSQL)** via `SqlDatabaseClient` / `TursoHttpDatabaseClient` (`POST /v2/pipeline`)
- **Redis GEO** via `RiderGeoLocationService` (live rider coordinates & nearest-rider searches)
- **RabbitMQ** via `DispatchMessagingConfig` & `DispatchEventPublisher` (async dispatch + DLQ)

## Required Environment Variables

```bash
TURSO_DATABASE_URL=libsql://your-db-your-org.turso.io
TURSO_AUTH_TOKEN=<your-turso-token>
TURSO_MIGRATIONS_ENABLED=true
REDIS_HOST=localhost
REDIS_PORT=6379
RABBITMQ_HOST=localhost
RABBITMQ_PORT=5672
RABBITMQ_USER=tomato_mq
RABBITMQ_PASSWORD=<your-mq-password>
```

## Commands (requires Java 21 & Maven 3.9+)

```bash
# Run unit tests (live Turso integration test is skipped unless TURSO_DATABASE_URL is set)
mvn test

# Run locally (applies pending V*.sql libSQL migrations when TURSO_MIGRATIONS_ENABLED=true)
mvn spring-boot:run

# Run live Turso integration test against a disposable/test Turso database
TURSO_DATABASE_URL=libsql://... TURSO_AUTH_TOKEN=... mvn test -Dtest=TursoLiveIntegrationTest

# Build JAR
mvn clean package
```

## Endpoints

- `GET /api/v1/health` — Service liveness payload (`status`, `service`, `timestamp`).
- `GET /api/v1/health/db` — Turso (libSQL) database connectivity check (`status`, `database`, `timestamp`).
- `GET /actuator/health` — Spring Boot Actuator health endpoint.
