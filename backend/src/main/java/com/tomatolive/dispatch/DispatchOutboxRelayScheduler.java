package com.tomatolive.dispatch;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Transactional outbox relay ensuring that dispatch events written when orders transition
 * to READY are reliably re-published to RabbitMQ even after temporary broker outages.
 */
@Component
public class DispatchOutboxRelayScheduler {

    private static final Logger log = LoggerFactory.getLogger(DispatchOutboxRelayScheduler.class);

    private final SqlDatabaseClient db;
    private final DispatchEventPublisher publisher;
    private final ObjectMapper objectMapper;
    private final int maxAttempts;

    public DispatchOutboxRelayScheduler(
            SqlDatabaseClient db,
            DispatchEventPublisher publisher,
            ObjectMapper objectMapper,
            @Value("${tomato.dispatch.max-outbox-attempts:10}") int maxAttempts
    ) {
        this.db = db;
        this.publisher = publisher;
        this.objectMapper = objectMapper;
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.outbox-relay-ms:5000}")
    public int relayPendingEvents() {
        Instant now = Instant.now();
        String nowIso = now.toString();

        SqlResult pending = db.execute(SqlStatement.of("""
                SELECT id, order_id, payload_json, attempts
                FROM dispatch_events
                WHERE status = 'PENDING'
                  AND attempts < ?
                ORDER BY created_at ASC
                LIMIT 50
                """, SqlParameter.integer(maxAttempts)));

        int published = 0;
        for (SqlRow row : pending.rows()) {
            String eventId = row.getString("id");
            String payloadJson = row.getString("payload_json");
            long attempts = row.getLong("attempts");
            try {
                DispatchEventPublisher.OrderDispatchEvent event = objectMapper.readValue(
                        payloadJson, DispatchEventPublisher.OrderDispatchEvent.class);
                publisher.publishOrderDispatchRequested(event);
                db.execute(SqlStatement.of("""
                        UPDATE dispatch_events
                        SET attempts = attempts + 1,
                            published_at = ?,
                            last_error = NULL,
                            updated_at = ?
                        WHERE id = ?
                          AND status = 'PENDING'
                        """,
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(eventId)
                ));
                published++;
            } catch (Exception ex) {
                long nextAttempts = attempts + 1;
                String nextStatus = nextAttempts >= maxAttempts ? "FAILED" : "PENDING";
                String err = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                if (err.length() > 240) {
                    err = err.substring(0, 240);
                }
                db.execute(SqlStatement.of("""
                        UPDATE dispatch_events
                        SET status = ?,
                            attempts = attempts + 1,
                            last_error = ?,
                            updated_at = ?
                        WHERE id = ?
                          AND status = 'PENDING'
                        """,
                        SqlParameter.text(nextStatus),
                        SqlParameter.text(err),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(eventId)
                ));
                log.debug("Outbox relay failed for event {} (attempt {}/{}): {}",
                        eventId, nextAttempts, maxAttempts, err);
            }
        }
        return published;
    }
}
