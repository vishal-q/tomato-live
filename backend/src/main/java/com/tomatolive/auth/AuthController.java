package com.tomatolive.auth;

import com.tomatolive.domain.UserAccount;
import com.tomatolive.domain.UserProfileRecord;
import com.tomatolive.domain.UserRole;
import com.tomatolive.repository.UserRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.security.JwtService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthController(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        if (userRepository.findByEmail(email).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An account with this email already exists");
        }
        // Self-registration supports CUSTOMER, RIDER, or RESTAURANT; ADMIN must be provisioned securely
        UserRole role = switch (request.role() == null ? UserRole.CUSTOMER : request.role()) {
            case RIDER -> UserRole.RIDER;
            case RESTAURANT -> UserRole.RESTAURANT;
            default -> UserRole.CUSTOMER;
        };

        Instant now = Instant.now();
        String userId = UUID.randomUUID().toString();
        String customerId = role == UserRole.CUSTOMER ? UUID.randomUUID().toString() : null;
        String restaurantId = role == UserRole.RESTAURANT ? UUID.randomUUID().toString() : null;
        String riderId = role == UserRole.RIDER ? UUID.randomUUID().toString() : null;

        UserAccount user = new UserAccount(
                userId,
                email,
                passwordEncoder.encode(request.password()),
                request.displayName().trim(),
                role,
                customerId,
                restaurantId,
                riderId,
                true,
                now,
                now
        );
        userRepository.registerWithProfile(user);
        String token = jwtService.issueToken(user);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(AuthResponse.from(user, token, jwtService.getExpirationSeconds()));
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        UserAccount user = userRepository.findByEmail(email)
                .filter(UserAccount::active)
                .filter(u -> passwordEncoder.matches(request.password(), u.passwordHash()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password"));
        String token = jwtService.issueToken(user);
        return ResponseEntity.ok(AuthResponse.from(user, token, jwtService.getExpirationSeconds()));
    }

    @GetMapping("/me")
    public ResponseEntity<UserSummary> me(@AuthenticationPrincipal AuthenticatedUser principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return ResponseEntity.ok(new UserSummary(
                principal.userId(),
                principal.email(),
                principal.displayName(),
                principal.role(),
                principal.customerId(),
                principal.restaurantId(),
                principal.riderId()
        ));
    }

    @GetMapping("/profile")
    public ResponseEntity<UserProfileRecord> getProfile(@AuthenticationPrincipal AuthenticatedUser principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        UserProfileRecord profile = userRepository.findProfileById(principal.userId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User profile not found"));
        return ResponseEntity.ok(profile);
    }

    @PutMapping("/profile")
    public ResponseEntity<UserProfileRecord> updateProfile(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @Valid @RequestBody UpdateProfileRequest request
    ) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        UserAccount existing = userRepository.findById(principal.userId())
                .filter(UserAccount::active)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User account not found"));

        String displayName = request.displayName().trim();
        String phone = request.phone() == null || request.phone().isBlank() ? null : request.phone().trim();
        String defaultAddress = request.defaultAddress() == null || request.defaultAddress().isBlank()
                ? null : request.defaultAddress().trim();

        boolean updated = userRepository.updateProfile(
                existing.id(),
                existing.role(),
                existing.customerId(),
                existing.restaurantId(),
                existing.riderId(),
                displayName,
                phone,
                defaultAddress,
                Instant.now()
        );
        if (!updated) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Profile update failed");
        }
        UserProfileRecord profile = userRepository.findProfileById(existing.id())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User profile not found"));
        return ResponseEntity.ok(profile);
    }

    @PostMapping("/change-password")
    public ResponseEntity<java.util.Map<String, Object>> changePassword(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @Valid @RequestBody ChangePasswordRequest request
    ) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        UserAccount user = userRepository.findById(principal.userId())
                .filter(UserAccount::active)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User account not found"));

        if (!passwordEncoder.matches(request.currentPassword(), user.passwordHash())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Current password is incorrect");
        }
        if (request.currentPassword().equals(request.newPassword())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "New password must differ from current password");
        }

        String newHash = passwordEncoder.encode(request.newPassword());
        if (!userRepository.updatePasswordHash(user.id(), newHash, Instant.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Password could not be updated");
        }
        return ResponseEntity.ok(java.util.Map.of("changed", true));
    }

    public record RegisterRequest(
            @NotBlank @Email String email,
            @NotBlank @Size(min = 8, max = 128) String password,
            @NotBlank @Size(min = 2, max = 80) String displayName,
            UserRole role
    ) {}

    public record LoginRequest(
            @NotBlank @Email String email,
            @NotBlank String password
    ) {}

    public record UpdateProfileRequest(
            @NotBlank @Size(min = 2, max = 80) String displayName,
            @Size(max = 32) String phone,
            @Size(max = 240) String defaultAddress
    ) {}

    public record ChangePasswordRequest(
            @NotBlank String currentPassword,
            @NotBlank @Size(min = 8, max = 128) String newPassword
    ) {}

    public record UserSummary(
            String id,
            String email,
            String displayName,
            UserRole role,
            String customerId,
            String restaurantId,
            String riderId
    ) {}

    public record AuthResponse(
            String accessToken,
            String tokenType,
            long expiresInSeconds,
            UserSummary user
    ) {
        static AuthResponse from(UserAccount user, String token, long expiresIn) {
            return new AuthResponse(
                    token,
                    "Bearer",
                    expiresIn,
                    new UserSummary(
                            user.id(),
                            user.email(),
                            user.displayName(),
                            user.role(),
                            user.customerId(),
                            user.restaurantId(),
                            user.riderId()
                    )
            );
        }
    }
}
