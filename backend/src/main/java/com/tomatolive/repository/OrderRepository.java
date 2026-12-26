package com.tomatolive.repository;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStatus;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * Repository for reading and updating orders using the isolated {@link SqlDatabaseClient}.
 */
@Repository
public class OrderRepository {

    private final SqlDatabaseClient db;

    public OrderRepository(SqlDatabaseClient db) {
        this.db = db;
    }

    public Optional<OrderRecord> findById(String orderId) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, customer_id, restaurant_id, assigned_rider_id, status,
                       total_cents, currency, delivery_address, version, created_at, updated_at
                FROM orders
                WHERE id = ?
                """, SqlParameter.text(orderId)));
        return result.firstRow().map(OrderRepository::mapRow);
    }

    public void insert(OrderRecord order) {
        db.execute(SqlStatement.of("""
                INSERT INTO orders (
                    id, customer_id, restaurant_id, assigned_rider_id, status,
                    total_cents, currency, delivery_address, version, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                SqlParameter.text(order.id()),
                SqlParameter.text(order.customerId()),
                SqlParameter.text(order.restaurantId()),
                SqlParameter.text(order.assignedRiderId()),
                SqlParameter.text(order.status().name()),
                SqlParameter.integer(order.totalCents()),
                SqlParameter.text(order.currency()),
                SqlParameter.text(order.deliveryAddress()),
                SqlParameter.integer(order.version()),
                SqlParameter.text(order.createdAt().toString()),
                SqlParameter.text(order.updatedAt().toString())
        ));
    }

    private static OrderRecord mapRow(SqlRow row) {
        return new OrderRecord(
                row.getString("id"),
                row.getString("customer_id"),
                row.getString("restaurant_id"),
                row.getString("assigned_rider_id"),
                OrderStatus.valueOf(row.getString("status")),
                row.getLong("total_cents"),
                row.getString("currency"),
                row.getString("delivery_address"),
                row.getLong("version"),
                Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("updated_at"))
        );
    }
}
