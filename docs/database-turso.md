# Turso (libSQL) Database Layer & Compatibility Evaluation

## Why HTTP `/v2/pipeline` Instead of a JDBC Driver

Before implementing the backend database layer, available Java/JDBC options for **hosted Turso (`libsql://` + `TURSO_AUTH_TOKEN`)** were evaluated against Spring Boot 3.4 requirements (HikariCP, prepared statements, transactions, conditional updates, and schema migrations):

| Option | Status & Compatibility Findings | Decision |
| --- | --- | --- |
| `com.dbeaver.jdbc:com.dbeaver.jdbc.driver.libsql` (1.0.x) | Pure-Java HTTP wrapper supporting basic `PreparedStatement`, but lacks full JDBC transaction / `setAutoCommit(false)` support (tracked as open issue in upstream repo). | Rejected for transactional order assignment. |
| `tech.turso:turso` (native Rust bindings) | Docs describe building platform-specific native binaries locally (`make publish_local`), not a mature drop-in Spring Boot + HikariCP + Hibernate stack. | Rejected due to native-binary & Spring Boot maturity risk. |
| `org.xerial:sqlite-jdbc` | Mature for **local file SQLite**, not for remote `libsql://` Turso Cloud HTTPS connections with Bearer JWT auth. | Not used for hosted Turso. |
| Hibernate JPA `SQLiteDialect` + Flyway | Depends on stateful JDBC metadata, `Connection.isValid()`, and JDBC transaction hooks that fail against stateless HTTP wrappers. | Removed. |
| **Turso Official HTTP API (`POST /v2/pipeline`)** | Official Hrana v2 protocol using Java 21 `HttpClient` + Jackson. Supports typed parameterized statements, `affected_row_count`, atomic conditional `batch` transactions, and interactive `baton` `BEGIN IMMEDIATE` transactions (5s transaction window, 10s idle timeout, explicit `close`). | **Adopted**, isolated behind `SqlDatabaseClient`. |

## Swappability

All repositories (`OrderRepository`, `RiderCapacityRepository`, `OrderAssignmentRepository`, `IdempotencyRepository`) and `LibSqlMigrationRunner` depend only on `com.tomatolive.db.SqlDatabaseClient`. To switch to another SQL database later (e.g., JDBC-backed), implement `SqlDatabaseClient` and `SqlTransaction` in a new adapter bean without changing repository or domain logic.

## Concurrency & Safety Guarantees

- **Parameterized Queries Only:** All arguments are sent via sealed `SqlParameter` values serialized as typed Hrana v2 JSON `args` (integers encoded as decimal strings per Hrana spec).
- **Atomic Rider Capacity Reservations:** `UPDATE riders SET active_orders = active_orders + 1, version = version + 1 ... WHERE id = ? AND status = 'AVAILABLE' AND active_orders < max_capacity AND version = ?`.
- **Atomic Order Assignment:** `OrderAssignmentRepository.assignOrderAtomically` opens a `BEGIN IMMEDIATE` interactive transaction via `inTransaction`, checks `affectedRowCount() == 1` for both the rider capacity update and the order status/version update, writes `rider_capacity_reservations` and `order_assignments` (guarded by partial `UNIQUE` indexes), and rolls back cleanly on any conflict or error.
- **Idempotency:** `IdempotencyRepository.tryClaim` uses `INSERT OR IGNORE` on `idempotency_keys.idempotency_key` (PRIMARY KEY) so only one concurrent caller wins execution.
- **No High-Frequency GPS Writes:** The `riders` table contains zero coordinate columns; live rider GPS data lives solely in Redis GEO.
