package com.tomatolive.repository;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.IdempotencyRecord;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * LibSQL-compatible idempotency store preventing duplicate execution on retried requests.
 */
@Repository
public class IdempotencyRepository {

    private final SqlDatabaseClient db;

    public IdempotencyRepository(SqlDatabaseClient db) {
        this.db = db;
    }

    /**
     * Atomically claims an idempotency key using {@code INSERT OR IGNORE}.
     * Returns {@code true} only for the caller that won the race to process this key.
     */
    public boolean tryClaim(
            String idempotencyKey,
            String requestScope,
            String requestHash,
            Duration ttl,
            Instant now
    ) {
        String nowIso = now.toString();
        String expiresIso = now.plus(ttl).toString();
        SqlResult result = db.execute(SqlStatement.of("""
                INSERT OR IGNORE INTO idempotency_keys (
                    idempotency_key, request_scope, request_hash, status,
                    created_at, updated_at, expires_at
                ) VALUES (?, ?, ?, 'IN_PROGRESS', ?, ?, ?)
                """,
                SqlParameter.text(idempotencyKey),
                SqlParameter.text(requestScope),
                SqlParameter.text(requestHash),
                SqlParameter.text(nowIso),
                SqlParameter.text(nowIso),
                SqlParameter.text(expiresIso)
        ));
        return result.affectedRowCount() == 1L;
    }

    public Optional<IdempotencyRecord> findByKey(String idempotencyKey) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT idempotency_key, request_scope, request_hash, status,
                       response_code, response_body, created_at, updated_at, expires_at
                FROM idempotency_keys
                WHERE idempotency_key = ?
                """, SqlParameter.text(idempotencyKey)));
        return result.firstRow().map(IdempotencyRepository::mapRow);
    }

    public boolean markCompleted(
            String idempotencyKey,
            int responseCode,
            String responseBody,
            Instant now
    ) {
        SqlResult result = db.execute(SqlStatement.of("""
                UPDATE idempotency_keys
                SET status = 'COMPLETED',
                    response_code = ?,
                    response_body = ?,
                    updated_at = ?
                WHERE idempotency_key = ?
                  AND status = 'IN_PROGRESS'
                """,
                SqlParameter.integer(responseCode),
                SqlParameter.text(responseBody),
                SqlParameter.text(now.toString()),
                SqlParameter.text(idempotencyKey)
        ));
        return result.affectedRowCount() == 1L;
    }

    public boolean markFailed(String idempotencyKey, Instant now) {
        SqlResult result = db.execute(SqlStatement.of("""
                UPDATE idempotency_keys
                SET status = 'FAILED',
                    updated_at = ?
                WHERE idempotency_key = ?
                  AND status = 'IN_PROGRESS'
                """,
                SqlParameter.text(now.toString()),
                SqlParameter.text(idempotencyKey)
        ));
        return result.affectedRowCount() == 1L;
    }

    private static IdempotencyRecord mapRow(SqlRow row) {
        Integer code = row.isNull("response_code") ? null : row.getInt("response_code");
        return new IdempotencyRecord(
                row.getString("idempotency_key"),
                row.getString("request_scope"),
                row.getString("request_hash"),
                row.getString("status"),
                code,
                row.getString("response_body"),
                Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("updated_at")),
                Instant.parse(row.getString("expires_at"))
        );
    }
}
