package com.tomatolive.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.domain.UserAccount;
import com.tomatolive.domain.UserRole;
import com.tomatolive.repository.UserRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.security.JwtService;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

class AuthControllerTest {

    private UserRepository userRepository;
    private PasswordEncoder passwordEncoder;
    private JwtService jwtService;
    private AuthController controller;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        passwordEncoder = new BCryptPasswordEncoder();
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("dev");
        jwtService = new JwtService("0123456789abcdef0123456789abcdef0123456789abcdef", 3600, env);
        controller = new AuthController(userRepository, passwordEncoder, jwtService);
    }

    @Test
    void registersCustomerWithBcryptAndReturnsJwt() {
        when(userRepository.findByEmail("new@example.test")).thenReturn(Optional.empty());

        ResponseEntity<AuthController.AuthResponse> res = controller.register(
                new AuthController.RegisterRequest("new@example.test", "StrongPass!1", "Alice", UserRole.CUSTOMER)
        );

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().accessToken()).isNotBlank();
        assertThat(res.getBody().user().role()).isEqualTo(UserRole.CUSTOMER);
        verify(userRepository).registerWithProfile(any(UserAccount.class));
    }

    @Test
    void rejectsDuplicateEmailRegistrationWith409() {
        Instant now = Instant.now();
        UserAccount existing = new UserAccount(
                "u-1", "dup@example.test", passwordEncoder.encode("StrongPass!1"), "Existing",
                UserRole.CUSTOMER, "c-1", null, null, true, now, now
        );
        when(userRepository.findByEmail("dup@example.test")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> controller.register(
                new AuthController.RegisterRequest("dup@example.test", "AnotherPass!2", "Dup", UserRole.CUSTOMER)
        ))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void logsInWithValidCredentialsAndRejectsInvalidPassword() {
        Instant now = Instant.now();
        UserAccount user = new UserAccount(
                "u-2", "alice@example.test", passwordEncoder.encode("CorrectHorse9"), "Alice",
                UserRole.RIDER, null, null, "r-2", true, now, now
        );
        when(userRepository.findByEmail("alice@example.test")).thenReturn(Optional.of(user));

        ResponseEntity<AuthController.AuthResponse> ok = controller.login(
                new AuthController.LoginRequest("alice@example.test", "CorrectHorse9")
        );
        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jwtService.parseAndVerify(ok.getBody().accessToken())).isPresent();

        assertThatThrownBy(() -> controller.login(
                new AuthController.LoginRequest("alice@example.test", "WrongPassword")
        ))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    @Test
    void changesPasswordOnlyWhenCurrentPasswordMatches() {
        Instant now = Instant.now();
        UserAccount user = new UserAccount(
                "u-3", "bob@example.test", passwordEncoder.encode("OldSecret123"), "Bob",
                UserRole.CUSTOMER, "c-3", null, null, true, now, now
        );
        AuthenticatedUser principal = new AuthenticatedUser(
                "u-3", "bob@example.test", "Bob", UserRole.CUSTOMER, "c-3", null, null
        );
        when(userRepository.findById("u-3")).thenReturn(Optional.of(user));
        when(userRepository.updatePasswordHash(eq("u-3"), any(String.class), any(Instant.class))).thenReturn(true);

        assertThatThrownBy(() -> controller.changePassword(
                principal, new AuthController.ChangePasswordRequest("WrongOld", "NewSecret456")
        ))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));

        ResponseEntity<Map<String, Object>> ok = controller.changePassword(
                principal, new AuthController.ChangePasswordRequest("OldSecret123", "NewSecret456")
        );
        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ok.getBody()).containsEntry("changed", true);
    }
}
