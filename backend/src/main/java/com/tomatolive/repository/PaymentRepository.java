package com.tomatolive.repository;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.PaymentRecord;
import com.tomatolive.domain.PaymentStatus;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentRepository {

    private final SqlDatabaseClient db;

    public PaymentRepository(SqlDatabaseClient db) {
        this.db = db;
    }

    public Optional<PaymentRecord> findByOrderId(String orderId) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, order_id, provider_payment_id, webhook_event_id,
                       amount_cents, currency, status, created_at, updated_at
                FROM payments
                WHERE order_id = ?
                """, SqlParameter.text(orderId)));
        return result.firstRow().map(PaymentRepository::mapRow);
    }

    public Optional<PaymentRecord> findByWebhookEventId(String eventId) {
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, order_id, provider_payment_id, webhook_event_id,
                       amount_cents, currency, status, created_at, updated_at
                FROM payments
                WHERE webhook_event_id = ?
                """, SqlParameter.text(eventId)));
        return result.firstRow().map(PaymentRepository::mapRow);
    }

    private static PaymentRecord mapRow(SqlRow row) {
        return new PaymentRecord(
                row.getString("id"),
                row.getString("order_id"),
                row.getString("provider_payment_id"),
                row.getString("webhook_event_id"),
                row.getLong("amount_cents"),
                row.getString("currency"),
                PaymentStatus.valueOf(row.getString("status")),
                Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("updated_at"))
        );
    }
}
