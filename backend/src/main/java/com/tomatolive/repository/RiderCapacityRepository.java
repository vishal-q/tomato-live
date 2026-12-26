package com.tomatolive.repository;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.RiderRecord;
import com.tomatolive.domain.RiderStatus;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * Repository for rider profile and concurrency-safe capacity state.
 * Rider GPS coordinates are intentionally NOT stored or queried here (see Redis GEO service).
 */
@Repository
public class RiderCapacityRepository {

    private final SqlDatabaseClient db;

    public RiderCapacityRepository(SqlDatabaseClient db) {
        this.db = db;
    }

    public Optional<RiderRecord> findById(String riderId) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, display_name, status, active_orders, max_capacity,
                       version, created_at, updated_at
                FROM riders
                WHERE id = ?
                """, SqlParameter.text(riderId)));
        return result.firstRow().map(RiderCapacityRepository::mapRow);
    }

    /**
     * Atomically reserves one unit of rider capacity using an optimistic conditional UPDATE.
     * Succeeds if and only if the rider is AVAILABLE, has spare capacity, and matches expectedVersion.
     */
    public boolean reserveCapacityAtomically(String riderId, long expectedVersion, Instant now) {
        SqlResult result = db.execute(SqlStatement.of("""
                UPDATE riders
                SET active_orders = active_orders + 1,
                    version = version + 1,
                    updated_at = ?
                WHERE id = ?
                  AND status = 'AVAILABLE'
                  AND active_orders < max_capacity
                  AND version = ?
                """,
                SqlParameter.text(now.toString()),
                SqlParameter.text(riderId),
                SqlParameter.integer(expectedVersion)
        ));
        return result.affectedRowCount() == 1L;
    }

    /**
     * Atomically releases one unit of rider capacity without ever dropping below zero.
     */
    public boolean releaseCapacityAtomically(String riderId, Instant now) {
        SqlResult result = db.execute(SqlStatement.of("""
                UPDATE riders
                SET active_orders = active_orders - 1,
                    version = version + 1,
                    updated_at = ?
                WHERE id = ?
                  AND active_orders > 0
                """,
                SqlParameter.text(now.toString()),
                SqlParameter.text(riderId)
        ));
        return result.affectedRowCount() == 1L;
    }

    private static RiderRecord mapRow(SqlRow row) {
        return new RiderRecord(
                row.getString("id"),
                row.getString("display_name"),
                RiderStatus.valueOf(row.getString("status")),
                row.getInt("active_orders"),
                row.getInt("max_capacity"),
                row.getLong("version"),
                Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("updated_at"))
        );
    }
}
