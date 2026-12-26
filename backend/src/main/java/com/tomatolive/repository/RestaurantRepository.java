package com.tomatolive.repository;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.MenuItemRecord;
import com.tomatolive.domain.RestaurantRecord;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class RestaurantRepository {

    private final SqlDatabaseClient db;

    public RestaurantRepository(SqlDatabaseClient db) {
        this.db = db;
    }

    public List<RestaurantRecord> findAll(boolean onlyOpen) {
        String sql = onlyOpen
                ? """
                  SELECT id, name, cuisine, address, is_open, pickup_latitude, pickup_longitude, created_at, updated_at
                  FROM restaurants WHERE is_open = 1 ORDER BY name ASC
                  """
                : """
                  SELECT id, name, cuisine, address, is_open, pickup_latitude, pickup_longitude, created_at, updated_at
                  FROM restaurants ORDER BY name ASC
                  """;
        return db.execute(SqlStatement.of(sql)).rows().stream().map(RestaurantRepository::mapRestaurant).toList();
    }

    public Optional<RestaurantRecord> findById(String id) {
        return db.execute(SqlStatement.of("""
                SELECT id, name, cuisine, address, is_open, pickup_latitude, pickup_longitude, created_at, updated_at
                FROM restaurants WHERE id = ?
                """, SqlParameter.text(id)))
                .firstRow().map(RestaurantRepository::mapRestaurant);
    }

    public List<MenuItemRecord> findMenuByRestaurant(String restaurantId) {
        return db.execute(SqlStatement.of("""
                SELECT id, restaurant_id, name, category, description, price_cents, currency,
                       is_vegetarian, is_available, created_at, updated_at
                FROM menu_items
                WHERE restaurant_id = ? AND is_available = 1
                ORDER BY category ASC, name ASC
                """, SqlParameter.text(restaurantId)))
                .rows().stream().map(RestaurantRepository::mapMenuItem).toList();
    }

    public List<MenuItemRecord> searchMenuItems(String query, Boolean vegetarian, Long maxPriceCents) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, restaurant_id, name, category, description, price_cents, currency,
                       is_vegetarian, is_available, created_at, updated_at
                FROM menu_items
                WHERE is_available = 1
                """);
        java.util.ArrayList<SqlParameter> args = new java.util.ArrayList<>();
        if (query != null && !query.isBlank()) {
            sql.append(" AND (lower(name) LIKE lower(?) OR lower(description) LIKE lower(?) OR lower(category) LIKE lower(?))");
            String pattern = "%" + query.trim() + "%";
            args.add(SqlParameter.text(pattern));
            args.add(SqlParameter.text(pattern));
            args.add(SqlParameter.text(pattern));
        }
        if (Boolean.TRUE.equals(vegetarian)) {
            sql.append(" AND is_vegetarian = 1");
        }
        if (maxPriceCents != null && maxPriceCents >= 0) {
            sql.append(" AND price_cents <= ?");
            args.add(SqlParameter.integer(maxPriceCents));
        }
        sql.append(" ORDER BY price_cents ASC LIMIT 20");
        SqlResult result = db.execute(new SqlStatement(sql.toString(), args));
        return result.rows().stream().map(RestaurantRepository::mapMenuItem).toList();
    }

    public List<MenuItemRecord> findMenuItemsByIds(String restaurantId, List<String> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", itemIds.stream().map(x -> "?").toList());
        java.util.ArrayList<SqlParameter> args = new java.util.ArrayList<>();
        args.add(SqlParameter.text(restaurantId));
        for (String id : itemIds) {
            args.add(SqlParameter.text(id));
        }
        SqlResult result = db.execute(new SqlStatement(
                "SELECT id, restaurant_id, name, category, description, price_cents, currency, "
                        + "is_vegetarian, is_available, created_at, updated_at "
                        + "FROM menu_items WHERE restaurant_id = ? AND is_available = 1 AND id IN (" + placeholders + ")",
                args
        ));
        return result.rows().stream().map(RestaurantRepository::mapMenuItem).toList();
    }

    private static RestaurantRecord mapRestaurant(SqlRow row) {
        return new RestaurantRecord(
                row.getString("id"),
                row.getString("name"),
                row.getString("cuisine"),
                row.getString("address"),
                row.getBoolean("is_open"),
                row.getDouble("pickup_latitude"),
                row.getDouble("pickup_longitude"),
                Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("updated_at"))
        );
    }

    private static MenuItemRecord mapMenuItem(SqlRow row) {
        return new MenuItemRecord(
                row.getString("id"),
                row.getString("restaurant_id"),
                row.getString("name"),
                row.getString("category"),
                row.getString("description"),
                row.getLong("price_cents"),
                row.getString("currency"),
                row.getBoolean("is_vegetarian"),
                row.getBoolean("is_available"),
                Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("updated_at"))
        );
    }
}
