package com.tomatolive.eval;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.UserAccount;
import com.tomatolive.domain.UserRole;
import com.tomatolive.geo.RiderLocationStore;
import com.tomatolive.repository.UserRepository;
import com.tomatolive.security.JwtService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Mandatory evaluator test hook: POST /api/eval/actors
 *
 * Strictly gated by ENABLE_EVAL_ENDPOINTS=true (disabled by default in production).
 *
 * Primary evaluator request contract:
 *   {
 *     "riders": n,
 *     "restaurants": n,
 *     "customers": n,
 *     "near": { "lat": number, "lng": number },
 *     "rider_capacity": 2
 *   }
 *
 * Primary evaluator response contract:
 *   {
 *     "riders": [{ "id": "...", "token": "...", "capacity": 2 }],
 *     "restaurants": [{ "id": "...", "token": "..." }],
 *     "customers": [{ "id": "...", "token": "..." }]
 *   }
 *
 * Also supports the optional explicit {@code actors: [...]} list format used by the
 * local load simulator. Never logs or returns plaintext passwords or secrets.
 */
@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(prefix = "tomato.eval", name = "enabled", havingValue = "true")
public class EvalActorsController {

    private static final int MAX_TOTAL_ACTORS = 250;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final SqlDatabaseClient db;
    private final RiderLocationStore locationStore;

    public EvalActorsController(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            SqlDatabaseClient db
    ) {
        this(userRepository, passwordEncoder, jwtService, db, null);
    }

    @Autowired
    public EvalActorsController(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            SqlDatabaseClient db,
            @Autowired(required = false) RiderLocationStore locationStore
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.db = db;
        this.locationStore = locationStore;
    }

    @PostMapping("/actors")
    public ResponseEntity<Map<String, Object>> provisionActors(
            @RequestBody(required = false) EvalActorsRequest request
    ) {
        Instant now = Instant.now();

        // Explicit actors[] compatibility branch for load simulator
        if (request != null && request.actors() != null && !request.actors().isEmpty()) {
            return provisionExplicitActors(request.actors(), now);
        }

        // Exact AccioJob evaluator contract branch: { riders, restaurants, customers, near, rider_capacity }
        int riderCount = request != null && request.riders() != null ? Math.max(0, request.riders()) : 1;
        int restaurantCount = request != null && request.restaurants() != null ? Math.max(0, request.restaurants()) : 1;
        int customerCount = request != null && request.customers() != null ? Math.max(0, request.customers()) : 1;
        int totalRequested = riderCount + restaurantCount + customerCount;
        if (totalRequested > MAX_TOTAL_ACTORS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Total requested actors exceeds maximum of " + MAX_TOTAL_ACTORS);
        }

        int riderCapacity = request != null && request.rider_capacity() != null && request.rider_capacity() >= 1
                ? Math.min(request.rider_capacity(), 20)
                : 2;

        double baseLat = request != null && request.near() != null && Double.isFinite(request.near().lat())
                ? request.near().lat()
                : 37.7749;
        double baseLng = request != null && request.near() != null && Double.isFinite(request.near().lng())
                ? request.near().lng()
                : -122.4194;
        if (baseLat < -90.0 || baseLat > 90.0 || baseLng < -180.0 || baseLng > 180.0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "near coordinates out of valid range");
        }

        String runTag = UUID.randomUUID().toString().substring(0, 8);
        String nowIso = now.toString();

        List<Map<String, Object>> ridersOut = new ArrayList<>();
        for (int i = 0; i < riderCount; i++) {
            String email = "eval-rider-" + runTag + "-" + i + "@example.test";
            UserAccount account = createActor(email, null, "Eval Rider " + (i + 1), UserRole.RIDER, now);
            String riderId = account.riderId();
            if (riderId != null) {
                db.execute(SqlStatement.of(
                        "UPDATE riders SET status = 'AVAILABLE', max_capacity = ?, updated_at = ? WHERE id = ?",
                        SqlParameter.integer(riderCapacity),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(riderId)
                ));
                if (locationStore != null && request != null && request.near() != null) {
                    double offset = (i % 5) * 0.001;
                    try {
                        locationStore.updateLocation(riderId, baseLat + offset, baseLng + offset);
                    } catch (RuntimeException ignored) {
                        // Redis may be temporarily unreachable; caller can push location via POST /api/riders/:id/location
                    }
                }
            }
            String token = jwtService.issueToken(account);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", riderId != null ? riderId : account.id());
            item.put("token", token);
            item.put("capacity", riderCapacity);
            ridersOut.add(item);
        }

        List<Map<String, Object>> restaurantsOut = new ArrayList<>();
        for (int i = 0; i < restaurantCount; i++) {
            String email = "eval-rest-" + runTag + "-" + i + "@example.test";
            UserAccount account = createActor(email, null, "Eval Restaurant " + (i + 1), UserRole.RESTAURANT, now);
            String restaurantId = account.restaurantId();
            if (restaurantId != null) {
                double restLat = baseLat + (i * 0.0005);
                double restLng = baseLng + (i * 0.0005);
                db.execute(SqlStatement.of(
                        "UPDATE restaurants SET pickup_latitude = ?, pickup_longitude = ?, is_open = 1, updated_at = ? WHERE id = ?",
                        SqlParameter.real(restLat),
                        SqlParameter.real(restLng),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(restaurantId)
                ));
                // Seed one available menu item so evaluator can immediately place orders
                db.execute(SqlStatement.of("""
                        INSERT OR IGNORE INTO menu_items (
                            id, restaurant_id, name, category, description, price_cents, currency,
                            is_vegetarian, is_available, created_at, updated_at
                        ) VALUES (?, ?, ?, 'Mains', 'Evaluator menu item', 1500, 'USD', 1, 1, ?, ?)
                        """,
                        SqlParameter.text("eval-item-" + runTag + "-" + i),
                        SqlParameter.text(restaurantId),
                        SqlParameter.text("Eval Dish " + (i + 1)),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso)
                ));
            }
            String token = jwtService.issueToken(account);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", restaurantId != null ? restaurantId : account.id());
            item.put("token", token);
            restaurantsOut.add(item);
        }

        List<Map<String, Object>> customersOut = new ArrayList<>();
        for (int i = 0; i < customerCount; i++) {
            String email = "eval-cust-" + runTag + "-" + i + "@example.test";
            UserAccount account = createActor(email, null, "Eval Customer " + (i + 1), UserRole.CUSTOMER, now);
            String customerId = account.customerId();
            String token = jwtService.issueToken(account);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", customerId != null ? customerId : account.id());
            item.put("token", token);
            customersOut.add(item);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("riders", ridersOut);
        response.put("restaurants", restaurantsOut);
        response.put("customers", customersOut);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    private ResponseEntity<Map<String, Object>> provisionExplicitActors(List<ActorSpec> specs, Instant now) {
        if (specs.size() > MAX_TOTAL_ACTORS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Maximum " + MAX_TOTAL_ACTORS + " actors per request");
        }
        List<Map<String, Object>> provisioned = new ArrayList<>();
        for (ActorSpec spec : specs) {
            if (spec == null || spec.email() == null || spec.email().isBlank()) {
                continue;
            }
            String email = spec.email().trim().toLowerCase(Locale.ROOT);
            UserRole role = parseRole(spec.role());
            String displayName = (spec.displayName() == null || spec.displayName().isBlank())
                    ? role.name() + " Eval Actor"
                    : spec.displayName().trim();

            Optional<UserAccount> existing = userRepository.findByEmail(email);
            UserAccount account;
            if (existing.isPresent()) {
                account = existing.get();
            } else {
                account = createActor(email, spec.password(), displayName, role, now);
                if (role == UserRole.RIDER && account.riderId() != null) {
                    String status = (spec.riderStatus() == null || spec.riderStatus().isBlank())
                            ? "AVAILABLE"
                            : spec.riderStatus().trim().toUpperCase(Locale.ROOT);
                    if (!List.of("AVAILABLE", "OFFLINE", "BUSY", "UNAVAILABLE").contains(status)) {
                        status = "AVAILABLE";
                    }
                    int maxCap = (spec.maxCapacity() != null && spec.maxCapacity() >= 1)
                            ? Math.min(spec.maxCapacity(), 20)
                            : 2;
                    db.execute(SqlStatement.of(
                            "UPDATE riders SET status = ?, max_capacity = ?, updated_at = ? WHERE id = ?",
                            SqlParameter.text(status),
                            SqlParameter.integer(maxCap),
                            SqlParameter.text(now.toString()),
                            SqlParameter.text(account.riderId())
                    ));
                }
            }

            String token = jwtService.issueToken(account);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("userId", account.id());
            item.put("email", account.email());
            item.put("displayName", account.displayName());
            item.put("role", account.role().name());
            item.put("customerId", account.customerId());
            item.put("restaurantId", account.restaurantId());
            item.put("riderId", account.riderId());
            item.put("accessToken", token);
            item.put("tokenType", "Bearer");
            item.put("created", existing.isEmpty());
            provisioned.add(item);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("actors", provisioned);
        response.put("count", provisioned.size());
        response.put("timestamp", now.toString());
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    private UserAccount createActor(String email, String rawPassword, String displayName, UserRole role, Instant now) {
        String password = (rawPassword == null || rawPassword.length() < 8)
                ? "EvalPass!" + UUID.randomUUID().toString().replace("-", "").substring(0, 12)
                : rawPassword;
        String userId = UUID.randomUUID().toString();
        String customerId = role == UserRole.CUSTOMER ? UUID.randomUUID().toString() : null;
        String restaurantId = role == UserRole.RESTAURANT ? UUID.randomUUID().toString() : null;
        String riderId = role == UserRole.RIDER ? UUID.randomUUID().toString() : null;

        UserAccount user = new UserAccount(
                userId,
                email,
                passwordEncoder.encode(password),
                displayName,
                role,
                customerId,
                restaurantId,
                riderId,
                true,
                now,
                now
        );
        userRepository.registerWithProfile(user);
        return user;
    }

    private static UserRole parseRole(String raw) {
        if (raw == null || raw.isBlank()) {
            return UserRole.CUSTOMER;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "RESTAURANT" -> UserRole.RESTAURANT;
            case "RIDER" -> UserRole.RIDER;
            case "ADMIN" -> UserRole.ADMIN;
            default -> UserRole.CUSTOMER;
        };
    }

    public record NearLocation(double lat, double lng) {}

    public record ActorSpec(
            String email,
            String password,
            String displayName,
            String role,
            String riderStatus,
            Integer maxCapacity
    ) {}

    public record EvalActorsRequest(
            Integer riders,
            Integer restaurants,
            Integer customers,
            NearLocation near,
            Integer rider_capacity,
            List<ActorSpec> actors
    ) {
        public EvalActorsRequest(List<ActorSpec> actors) {
            this(null, null, null, null, null, actors);
        }
    }
}
