package com.tomatolive.security;

import com.tomatolive.domain.UserAccount;
import com.tomatolive.domain.UserRole;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.Optional;
import javax.crypto.SecretKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * Stateless HS256 JWT signing and verification service for all four roles:
 * CUSTOMER, RESTAURANT, RIDER, and ADMIN.
 */
@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);
    private static final int MIN_SECRET_BYTES = 32;

    private final SecretKey signingKey;
    private final long expirationSeconds;

    public JwtService(
            @Value("${tomato.security.jwt-secret:}") String configuredSecret,
            @Value("${tomato.security.jwt-expiration-seconds:86400}") long expirationSeconds,
            Environment env
    ) {
        this.expirationSeconds = expirationSeconds;
        boolean devProfile = Arrays.stream(env.getActiveProfiles())
                .anyMatch(p -> "dev".equalsIgnoreCase(p) || "local".equalsIgnoreCase(p) || "test".equalsIgnoreCase(p));

        if (configuredSecret == null || configuredSecret.isBlank()) {
            if (!devProfile) {
                throw new IllegalStateException("JWT_SECRET must be set in non-dev environments");
            }
            byte[] randomBytes = new byte[MIN_SECRET_BYTES];
            new SecureRandom().nextBytes(randomBytes);
            this.signingKey = Keys.hmacShaKeyFor(randomBytes);
            log.warn("JWT_SECRET is unset; using an ephemeral in-memory dev key (tokens invalidate on restart).");
        } else {
            byte[] secretBytes = configuredSecret.getBytes(StandardCharsets.UTF_8);
            if (secretBytes.length < MIN_SECRET_BYTES) {
                throw new IllegalStateException("JWT_SECRET must be at least 32 bytes for HS256");
            }
            this.signingKey = Keys.hmacShaKeyFor(secretBytes);
        }
    }

    public String issueToken(UserAccount user) {
        Instant now = Instant.now();
        Instant expiry = now.plusSeconds(expirationSeconds);
        return Jwts.builder()
                .subject(user.id())
                .claim("email", user.email())
                .claim("name", user.displayName())
                .claim("role", user.role().name())
                .claim("customerId", user.customerId())
                .claim("restaurantId", user.restaurantId())
                .claim("riderId", user.riderId())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
    }

    public Optional<AuthenticatedUser> parseAndVerify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            String userId = claims.getSubject();
            String email = claims.get("email", String.class);
            String name = claims.get("name", String.class);
            String roleStr = claims.get("role", String.class);
            String customerId = claims.get("customerId", String.class);
            String restaurantId = claims.get("restaurantId", String.class);
            String riderId = claims.get("riderId", String.class);
            if (userId == null || roleStr == null) {
                return Optional.empty();
            }
            return Optional.of(new AuthenticatedUser(
                    userId,
                    email,
                    name,
                    UserRole.valueOf(roleStr),
                    customerId,
                    restaurantId,
                    riderId
            ));
        } catch (JwtException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public long getExpirationSeconds() {
        return expirationSeconds;
    }
}
