package com.tomatolive.admin;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.dispatch.DispatchOfferService;
import com.tomatolive.domain.DispatchOfferRecord;
import com.tomatolive.domain.UserProfileRecord;
import com.tomatolive.repository.UserRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin / Operations dashboard overview APIs protected by ROLE_ADMIN.
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminDashboardController {

    private final SqlDatabaseClient db;
    private final DispatchOfferService dispatchOfferService;
    private final UserRepository userRepository;

    public AdminDashboardController(
            SqlDatabaseClient db,
            DispatchOfferService dispatchOfferService,
            UserRepository userRepository
    ) {
        this.db = db;
        this.dispatchOfferService = dispatchOfferService;
        this.userRepository = userRepository;
    }

    @GetMapping("/users")
    public List<UserProfileRecord> listUsers() {
        return userRepository.listUserProfiles(100);
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        List<Map<String, Object>> ordersByStatus = db.execute(SqlStatement.of("""
                SELECT status, COUNT(*) AS count
                FROM orders
                GROUP BY status
                """)).rows().stream().map(r -> r.values()).toList();

        List<Map<String, Object>> riders = db.execute(SqlStatement.of("""
                SELECT id, display_name, status, active_orders, max_capacity, updated_at
                FROM riders
                ORDER BY status ASC, display_name ASC
                LIMIT 100
                """)).rows().stream().map(r -> r.values()).toList();

        List<DispatchOfferRecord> pendingOffers = dispatchOfferService.findAllPending(Instant.now());

        long pendingOutbox = db.execute(SqlStatement.of(
                "SELECT COUNT(*) AS count FROM dispatch_events WHERE status = 'PENDING'"
        )).firstRow().map(r -> r.getLong("count")).orElse(0L);

        return Map.of(
                "ordersByStatus", ordersByStatus,
                "riders", riders,
                "pendingDispatchOffers", pendingOffers,
                "pendingOutboxEvents", pendingOutbox,
                "databaseDialect", db.dialectName(),
                "timestamp", Instant.now().toString()
        );
    }
}
