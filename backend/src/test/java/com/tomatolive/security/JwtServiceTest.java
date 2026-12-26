package com.tomatolive.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomatolive.domain.UserAccount;
import com.tomatolive.domain.UserRole;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class JwtServiceTest {

    @Test
    void issuesAndVerifiesStatelessJwtToken() {
        MockEnvironment env = new MockEnvironment().withProperty("test", "1");
        env.setActiveProfiles("dev");
        String secret = "0123456789abcdef0123456789abcdef0123456789abcdef";
        JwtService service = new JwtService(secret, 3600, env);

        Instant now = Instant.now();
        UserAccount user = new UserAccount(
                "user-1", "alice@example.test", "hash", "Alice", UserRole.CUSTOMER,
                "cust-1", null, null, true, now, now
        );

        String token = service.issueToken(user);
        Optional<AuthenticatedUser> parsed = service.parseAndVerify(token);

        assertThat(parsed).isPresent();
        assertThat(parsed.get().userId()).isEqualTo("user-1");
        assertThat(parsed.get().role()).isEqualTo(UserRole.CUSTOMER);
        assertThat(parsed.get().customerId()).isEqualTo("cust-1");
        assertThat(parsed.get().restaurantId()).isNull();
    }

    @Test
    void rejectsTamperedTokenAndBlankSecretInProd() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        assertThatThrownBy(() -> new JwtService("", 3600, prodEnv))
                .isInstanceOf(IllegalStateException.class);

        MockEnvironment devEnv = new MockEnvironment();
        devEnv.setActiveProfiles("dev");
        JwtService service = new JwtService("0123456789abcdef0123456789abcdef", 3600, devEnv);
        assertThat(service.parseAndVerify("invalid.token.value")).isEmpty();
    }

    @Test
    void preservesRestaurantRoleAndRestaurantIdClaim() {
        MockEnvironment devEnv = new MockEnvironment();
        devEnv.setActiveProfiles("dev");
        JwtService service = new JwtService("0123456789abcdef0123456789abcdef0123456789abcdef", 3600, devEnv);

        Instant now = Instant.now();
        UserAccount restaurantUser = new UserAccount(
                "user-rest-1", "kitchen@example.test", "hash", "Tomato Kitchen", UserRole.RESTAURANT,
                null, "rest-sf-01", null, true, now, now
        );

        String token = service.issueToken(restaurantUser);
        Optional<AuthenticatedUser> parsed = service.parseAndVerify(token);

        assertThat(parsed).isPresent();
        assertThat(parsed.get().role()).isEqualTo(UserRole.RESTAURANT);
        assertThat(parsed.get().restaurantId()).isEqualTo("rest-sf-01");
        assertThat(parsed.get().customerId()).isNull();
        assertThat(parsed.get().riderId()).isNull();
    }
}
