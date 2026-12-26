package com.tomatolive.eval;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.payments.WebhookSignatureVerifier;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Evaluation & smoke-test endpoints strictly gated by ENABLE_EVAL_ENDPOINTS=true
 * and ROLE_ADMIN in SecurityConfig. Disabled in production deployments.
 */
@RestController
@RequestMapping("/api/v1/eval")
@ConditionalOnProperty(prefix = "tomato.eval", name = "enabled", havingValue = "true")
public class EvalController {

    private final SqlDatabaseClient db;
    private final WebhookSignatureVerifier signatureVerifier;

    public EvalController(SqlDatabaseClient db, WebhookSignatureVerifier signatureVerifier) {
        this.db = db;
        this.signatureVerifier = signatureVerifier;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of(
                "evalEnabled", true,
                "databaseDialect", db.dialectName(),
                "databaseReachable", db.ping(),
                "timestamp", Instant.now().toString()
        );
    }

    @PostMapping("/seed")
    public Map<String, Object> seedSampleCatalog() {
        Instant now = Instant.now();
        String nowIso = now.toString();
        String validUntil = now.plus(365, ChronoUnit.DAYS).toString();

        db.executeTransaction(List.of(
                SqlStatement.of("""
                        INSERT OR IGNORE INTO restaurants (
                            id, name, cuisine, address, is_open, pickup_latitude, pickup_longitude, created_at, updated_at
                        ) VALUES (?, ?, ?, ?, 1, ?, ?, ?, ?)
                        """,
                        SqlParameter.text("rest-hearth-tomato"),
                        SqlParameter.text("Hearth & Vine Kitchen"),
                        SqlParameter.text("Wood-Fired Italian"),
                        SqlParameter.text("412 Valencia St, San Francisco"),
                        SqlParameter.real(37.7662),
                        SqlParameter.real(-122.4216),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso)
                ),
                SqlStatement.of("""
                        INSERT OR IGNORE INTO menu_items (
                            id, restaurant_id, name, category, description, price_cents, currency, is_vegetarian, is_available, created_at, updated_at
                        ) VALUES (?, ?, ?, ?, ?, ?, 'USD', ?, 1, ?, ?)
                        """,
                        SqlParameter.text("item-margherita"),
                        SqlParameter.text("rest-hearth-tomato"),
                        SqlParameter.text("San Marzano Margherita"),
                        SqlParameter.text("Wood-Fired Pizza"),
                        SqlParameter.text("Crushed plum tomatoes, fior di latte, basil, cold-pressed olive oil."),
                        SqlParameter.integer(1650),
                        SqlParameter.bool(true),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso)
                ),
                SqlStatement.of("""
                        INSERT OR IGNORE INTO menu_items (
                            id, restaurant_id, name, category, description, price_cents, currency, is_vegetarian, is_available, created_at, updated_at
                        ) VALUES (?, ?, ?, ?, ?, ?, 'USD', ?, 1, ?, ?)
                        """,
                        SqlParameter.text("item-spicy-vodka"),
                        SqlParameter.text("rest-hearth-tomato"),
                        SqlParameter.text("Calabrian Rigatoni"),
                        SqlParameter.text("Fresh Pasta"),
                        SqlParameter.text("Bronze-die rigatoni tossed in roasted tomato cream with Calabrian chili."),
                        SqlParameter.integer(1800),
                        SqlParameter.bool(true),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso)
                ),
                SqlStatement.of("""
                        INSERT OR IGNORE INTO offers (
                            id, code, title, description, discount_type, discount_value,
                            min_order_cents, max_discount_cents, usage_limit, used_count,
                            is_active, valid_from, valid_until, version, created_at, updated_at
                        ) VALUES (?, ?, ?, ?, 'PERCENT', 20, 1500, 1000, 500, 0, 1, ?, ?, 0, ?, ?)
                        """,
                        SqlParameter.text("offer-save20"),
                        SqlParameter.text("TOMATO20"),
                        SqlParameter.text("20% off orders over $15"),
                        SqlParameter.text("Up to $10 off your order during local evaluation."),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(validUntil),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso)
                )
        ));
        return Map.of("seeded", true, "timestamp", nowIso);
    }

    @PostMapping("/sign-webhook")
    public Map<String, String> signWebhook(@RequestBody String rawPayload) {
        return Map.of("signature", "sha256=" + signatureVerifier.computeHex(rawPayload));
    }
}
