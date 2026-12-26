package com.tomatolive.repository;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.OrderStatusHistoryRecord;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class OrderStatusHistoryRepository {

    private final SqlDatabaseClient db;

    public OrderStatusHistoryRepository(SqlDatabaseClient db) {
        this.db = db;
    }

    public List<OrderStatusHistoryRecord> findByOrderId(String orderId) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
                FROM order_status_history
                WHERE order_id = ?
                ORDER BY created_at ASC
                """, SqlParameter.text(orderId)));
        return result.rows().stream().map(OrderStatusHistoryRepository::mapRow).toList();
    }

    public void append(
            String orderId,
            String fromStatus,
            OrderStatus toStatus,
            String actorRole,
            String actorId,
            String note,
            Instant now
    ) {
        db.execute(SqlStatement.of("""
                INSERT INTO order_status_history (
                    id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                SqlParameter.text(UUID.randomUUID().toString()),
                SqlParameter.text(orderId),
                SqlParameter.text(fromStatus),
                SqlParameter.text(toStatus.name()),
                SqlParameter.text(actorRole),
                SqlParameter.text(actorId),
                SqlParameter.text(note == null ? "" : note),
                SqlParameter.text(now.toString())
        ));
    }

    private static OrderStatusHistoryRecord mapRow(SqlRow row) {
        return new OrderStatusHistoryRecord(
                row.getString("id"),
                row.getString("order_id"),
                row.getString("from_status"),
                OrderStatus.valueOf(row.getString("to_status")),
                row.getString("actor_role"),
                row.getString("actor_id"),
                row.getString("note"),
                Instant.parse(row.getString("created_at"))
        );
    }
}
