# Infrastructure

Local service configurations mounted by the root `docker-compose.yml`:

- `redis/redis.conf` — Redis local configuration (AOF enabled; stores live rider GEO index)
- `rabbitmq/rabbitmq.conf` — RabbitMQ broker and management listener settings

> **Note:** The primary relational database (**Turso / libSQL**) is hosted externally and configured via `TURSO_DATABASE_URL` and `TURSO_AUTH_TOKEN`. PostgreSQL has been removed.
