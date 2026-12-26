package com.tomatolive.repository;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.UserAccount;
import com.tomatolive.domain.UserProfileRecord;
import com.tomatolive.domain.UserRole;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {

    private final SqlDatabaseClient db;

    public UserRepository(SqlDatabaseClient db) {
        this.db = db;
    }

    public Optional<UserAccount> findByEmail(String email) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, email, password_hash, display_name, role,
                       customer_id, restaurant_id, rider_id,
                       is_active, created_at, updated_at
                FROM users
                WHERE lower(email) = lower(?)
                """, SqlParameter.text(email)));
        return result.firstRow().map(UserRepository::mapRow);
    }

    public Optional<UserAccount> findById(String userId) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, email, password_hash, display_name, role,
                       customer_id, restaurant_id, rider_id,
                       is_active, created_at, updated_at
                FROM users
                WHERE id = ?
                """, SqlParameter.text(userId)));
        return result.firstRow().map(UserRepository::mapRow);
    }

    public Optional<UserProfileRecord> findProfileById(String userId) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, email, display_name, role, phone, default_address,
                       customer_id, restaurant_id, rider_id,
                       is_active, created_at, updated_at
                FROM users
                WHERE id = ?
                """, SqlParameter.text(userId)));
        return result.firstRow().map(UserRepository::mapProfileRow);
    }

    public List<UserProfileRecord> listUserProfiles(int limit) {
        int bounded = Math.max(1, Math.min(limit, 200));
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, email, display_name, role, phone, default_address,
                       customer_id, restaurant_id, rider_id,
                       is_active, created_at, updated_at
                FROM users
                ORDER BY created_at DESC
                LIMIT ?
                """, SqlParameter.integer(bounded)));
        return result.rows().stream().map(UserRepository::mapProfileRow).toList();
    }

    public boolean updateProfile(
            String userId,
            UserRole role,
            String customerId,
            String restaurantId,
            String riderId,
            String displayName,
            String phone,
            String defaultAddress,
            Instant now
    ) {
        String nowIso = now.toString();
        return db.inTransaction(tx -> {
            SqlResult updated = tx.execute(SqlStatement.of("""
                    UPDATE users
                    SET display_name = ?,
                        phone = ?,
                        default_address = ?,
                        updated_at = ?
                    WHERE id = ?
                    """,
                    SqlParameter.text(displayName),
                    SqlParameter.text(phone),
                    SqlParameter.text(defaultAddress),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(userId)
            ));
            if (updated.affectedRowCount() != 1L) {
                tx.rollback();
                return false;
            }
            if (role == UserRole.CUSTOMER && customerId != null) {
                tx.execute(SqlStatement.of(
                        "UPDATE customers SET display_name = ?, updated_at = ? WHERE id = ?",
                        SqlParameter.text(displayName), SqlParameter.text(nowIso), SqlParameter.text(customerId)));
            } else if (role == UserRole.RIDER && riderId != null) {
                tx.execute(SqlStatement.of(
                        "UPDATE riders SET display_name = ?, updated_at = ? WHERE id = ?",
                        SqlParameter.text(displayName), SqlParameter.text(nowIso), SqlParameter.text(riderId)));
            } else if (role == UserRole.RESTAURANT && restaurantId != null) {
                tx.execute(SqlStatement.of(
                        "UPDATE restaurants SET name = ?, updated_at = ? WHERE id = ?",
                        SqlParameter.text(displayName), SqlParameter.text(nowIso), SqlParameter.text(restaurantId)));
            }
            return true;
        });
    }

    public boolean updatePasswordHash(String userId, String newPasswordHash, Instant now) {
        SqlResult result = db.execute(SqlStatement.of("""
                UPDATE users
                SET password_hash = ?,
                    updated_at = ?
                WHERE id = ?
                  AND is_active = 1
                """,
                SqlParameter.text(newPasswordHash),
                SqlParameter.text(now.toString()),
                SqlParameter.text(userId)
        ));
        return result.affectedRowCount() == 1L;
    }

    public void registerWithProfile(UserAccount user) {
        String nowIso = user.createdAt().toString();
        if (user.role() == UserRole.CUSTOMER && user.customerId() != null) {
            db.executeTransaction(List.of(
                    SqlStatement.of("""
                            INSERT INTO customers (id, email, display_name, created_at, updated_at)
                            VALUES (?, ?, ?, ?, ?)
                            """,
                            SqlParameter.text(user.customerId()),
                            SqlParameter.text(user.email()),
                            SqlParameter.text(user.displayName()),
                            SqlParameter.text(nowIso),
                            SqlParameter.text(nowIso)
                    ),
                    insertUserStatement(user)
            ));
        } else if (user.role() == UserRole.RIDER && user.riderId() != null) {
            db.executeTransaction(List.of(
                    SqlStatement.of("""
                            INSERT INTO riders (id, display_name, status, active_orders, max_capacity, version, created_at, updated_at)
                            VALUES (?, ?, 'OFFLINE', 0, 2, 0, ?, ?)
                            """,
                            SqlParameter.text(user.riderId()),
                            SqlParameter.text(user.displayName()),
                            SqlParameter.text(nowIso),
                            SqlParameter.text(nowIso)
                    ),
                    insertUserStatement(user)
            ));
        } else if (user.role() == UserRole.RESTAURANT && user.restaurantId() != null) {
            db.executeTransaction(List.of(
                    SqlStatement.of("""
                            INSERT INTO restaurants (
                                id, name, cuisine, address, is_open, pickup_latitude, pickup_longitude, created_at, updated_at
                            ) VALUES (?, ?, 'Contemporary', 'Address pending update', 1, 37.7749, -122.4194, ?, ?)
                            """,
                            SqlParameter.text(user.restaurantId()),
                            SqlParameter.text(user.displayName()),
                            SqlParameter.text(nowIso),
                            SqlParameter.text(nowIso)
                    ),
                    insertUserStatement(user)
            ));
        } else {
            db.execute(insertUserStatement(user));
        }
    }

    private SqlStatement insertUserStatement(UserAccount user) {
        return SqlStatement.of("""
                INSERT INTO users (
                    id, email, password_hash, display_name, role,
                    customer_id, restaurant_id, rider_id,
                    is_active, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                SqlParameter.text(user.id()),
                SqlParameter.text(user.email()),
                SqlParameter.text(user.passwordHash()),
                SqlParameter.text(user.displayName()),
                SqlParameter.text(user.role().name()),
                SqlParameter.text(user.customerId()),
                SqlParameter.text(user.restaurantId()),
                SqlParameter.text(user.riderId()),
                SqlParameter.bool(user.active()),
                SqlParameter.text(user.createdAt().toString()),
                SqlParameter.text(user.updatedAt().toString())
        );
    }

    private static UserAccount mapRow(SqlRow row) {
        return new UserAccount(
                row.getString("id"),
                row.getString("email"),
                row.getString("password_hash"),
                row.getString("display_name"),
                UserRole.valueOf(row.getString("role")),
                row.getString("customer_id"),
                row.getString("restaurant_id"),
                row.getString("rider_id"),
                row.getBoolean("is_active"),
                Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("updated_at"))
        );
    }

    private static UserProfileRecord mapProfileRow(SqlRow row) {
        return new UserProfileRecord(
                row.getString("id"),
                row.getString("email"),
                row.getString("display_name"),
                UserRole.valueOf(row.getString("role")),
                row.getString("phone"),
                row.getString("default_address"),
                row.getString("customer_id"),
                row.getString("restaurant_id"),
                row.getString("rider_id"),
                row.getBoolean("is_active"),
                Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("updated_at"))
        );
    }
}
