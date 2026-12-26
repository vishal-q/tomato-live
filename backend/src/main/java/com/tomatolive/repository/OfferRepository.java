package com.tomatolive.repository;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.OfferRecord;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class OfferRepository {

    private final SqlDatabaseClient db;

    public OfferRepository(SqlDatabaseClient db) {
        this.db = db;
    }

    public List<OfferRecord> findActive(Instant now) {
        String nowIso = now.toString();
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, code, title, description, discount_type, discount_value,
                       min_order_cents, max_discount_cents, usage_limit, used_count,
                       is_active, valid_from, valid_until, version, created_at, updated_at
                FROM offers
                WHERE is_active = 1 AND valid_from <= ? AND valid_until >= ?
                ORDER BY min_order_cents ASC, code ASC
                """, SqlParameter.text(nowIso), SqlParameter.text(nowIso)));
        return result.rows().stream().map(OfferRepository::mapRow).toList();
    }

    public Optional<OfferRecord> findByCode(String code) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, code, title, description, discount_type, discount_value,
                       min_order_cents, max_discount_cents, usage_limit, used_count,
                       is_active, valid_from, valid_until, version, created_at, updated_at
                FROM offers
                WHERE upper(code) = upper(?)
                """, SqlParameter.text(code)));
        return result.firstRow().map(OfferRepository::mapRow);
    }

    private static OfferRecord mapRow(SqlRow row) {
        Long maxDiscount = row.isNull("max_discount_cents") ? null : row.getLong("max_discount_cents");
        Integer usageLimit = row.isNull("usage_limit") ? null : row.getInt("usage_limit");
        return new OfferRecord(
                row.getString("id"),
                row.getString("code"),
                row.getString("title"),
                row.getString("description"),
                row.getString("discount_type"),
                row.getLong("discount_value"),
                row.getLong("min_order_cents"),
                maxDiscount,
                usageLimit,
                row.getInt("used_count"),
                row.getBoolean("is_active"),
                Instant.parse(row.getString("valid_from")),
                Instant.parse(row.getString("valid_until")),
                row.getLong("version"),
                Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("updated_at"))
        );
    }
}
