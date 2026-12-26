package com.tomatolive.db.turso;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.OrderAssignmentResult;
import com.tomatolive.repository.IdempotencyRepository;
import com.tomatolive.repository.OrderAssignmentRepository;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Live Turso (libSQL) integration test.
 * Skipped automatically when TURSO_DATABASE_URL is not configured in the environment.
 *
 * Run against a test Turso database with:
 *   TURSO_DATABASE_URL=libsql://... TURSO_AUTH_TOKEN=... mvn test -Dtest=TursoLiveIntegrationTest
 */
@EnabledIfEnvironmentVariable(named = "TURSO_DATABASE_URL", matches = ".+")
class TursoLiveIntegrationTest {

    @Test
    void connectsRunsMigrationsAndEnforcesAtomicOrderAssignmentAndIdempotency() {
        TursoProperties props = new TursoProperties();
        props.setDatabaseUrl(System.getenv("TURSO_DATABASE_URL"));
        props.setAuthToken(System.getenv("TURSO_AUTH_TOKEN"));

        SqlDatabaseClient db = new TursoHttpDatabaseClient(
                props.resolvePipelineUri(),
                props.getAuthToken(),
                HttpClient.newHttpClient(),
                new ObjectMapper(),
                Duration.ofSeconds(5)
        );

        assertThat(db.ping()).isTrue();
        new LibSqlMigrationRunner(db).migrate();

        String suffix = UUID.randomUUID().toString();
        Instant now = Instant.now();
        String nowIso = now.toString();
        String customerId = "cust-" + suffix;
        String restaurantId = "rest-" + suffix;
        String riderId = "rider-" + suffix;
        String orderId = "order-" + suffix;
        String idemKey = "idem-" + suffix;

        db.executeTransaction(List.of(
                SqlStatement.of(
                        "INSERT INTO customers (id, email, display_name, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
                        SqlParameter.text(customerId),
                        SqlParameter.text(suffix + "@example.test"),
                        SqlParameter.text("Test Customer"),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso)
                ),
                SqlStatement.of(
                        "INSERT INTO restaurants (id, name, address, is_open, created_at, updated_at) VALUES (?, ?, ?, 1, ?, ?)",
                        SqlParameter.text(restaurantId),
                        SqlParameter.text("Test Kitchen"),
                        SqlParameter.text("1 Test Way"),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso)
                ),
                SqlStatement.of(
                        "INSERT INTO riders (id, display_name, status, active_orders, max_capacity, version, created_at, updated_at) VALUES (?, ?, 'AVAILABLE', 0, 1, 0, ?, ?)",
                        SqlParameter.text(riderId),
                        SqlParameter.text("Test Rider"),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso)
                ),
                SqlStatement.of(
                        "INSERT INTO orders (id, customer_id, restaurant_id, status, total_cents, currency, delivery_address, version, created_at, updated_at) VALUES (?, ?, ?, 'PENDING_ASSIGNMENT', 1500, 'USD', '2 Test Ave', 0, ?, ?)",
                        SqlParameter.text(orderId),
                        SqlParameter.text(customerId),
                        SqlParameter.text(restaurantId),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso)
                )
        ));

        try {
            // 1. Atomic assignment succeeds once and rejects stale version / double assignment
            OrderAssignmentRepository assignmentRepo = new OrderAssignmentRepository(db);
            OrderAssignmentResult first = assignmentRepo.assignOrderAtomically(orderId, 0L, riderId, 0L, now);
            OrderAssignmentResult second = assignmentRepo.assignOrderAtomically(orderId, 0L, riderId, 0L, now);
            assertThat(first.assigned()).isTrue();
            assertThat(second.assigned()).isFalse();

            // 2. Idempotency claim succeeds only once
            IdempotencyRepository idemRepo = new IdempotencyRepository(db);
            assertThat(idemRepo.tryClaim(idemKey, "POST /orders", "hash-1", Duration.ofMinutes(5), now)).isTrue();
            assertThat(idemRepo.tryClaim(idemKey, "POST /orders", "hash-1", Duration.ofMinutes(5), now)).isFalse();
        } finally {
            db.executeTransaction(List.of(
                    SqlStatement.of("DELETE FROM orders WHERE id = ?", SqlParameter.text(orderId)),
                    SqlStatement.of("DELETE FROM riders WHERE id = ?", SqlParameter.text(riderId)),
                    SqlStatement.of("DELETE FROM restaurants WHERE id = ?", SqlParameter.text(restaurantId)),
                    SqlStatement.of("DELETE FROM customers WHERE id = ?", SqlParameter.text(customerId)),
                    SqlStatement.of("DELETE FROM idempotency_keys WHERE idempotency_key = ?", SqlParameter.text(idemKey))
            ));
        }
    }
}
