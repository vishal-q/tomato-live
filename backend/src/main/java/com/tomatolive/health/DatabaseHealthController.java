package com.tomatolive.health;

import com.tomatolive.db.SqlDatabaseClient;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dedicated database readiness endpoint verifying Turso (libSQL) connectivity
 * without altering the existing {@code GET /api/v1/health} contract.
 */
@RestController
@RequestMapping("/api/v1/health/db")
public class DatabaseHealthController {

    private final SqlDatabaseClient db;

    public DatabaseHealthController(SqlDatabaseClient db) {
        this.db = db;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> databaseHealth() {
        boolean reachable = db.ping();
        Map<String, Object> body = Map.of(
                "status", reachable ? "UP" : "DOWN",
                "database", db.dialectName(),
                "timestamp", Instant.now().toString()
        );
        return ResponseEntity.status(reachable ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .body(body);
    }
}
