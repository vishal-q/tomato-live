package com.tomatolive.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.UserAccount;
import com.tomatolive.domain.UserRole;
import com.tomatolive.geo.RiderLocationStore;
import com.tomatolive.repository.UserRepository;
import com.tomatolive.security.JwtService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

class EvalActorsControllerTest {

    private UserRepository userRepository;
    private PasswordEncoder passwordEncoder;
    private JwtService jwtService;
    private SqlDatabaseClient db;
    private RiderLocationStore locationStore;
    private EvalActorsController controller;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        passwordEncoder = new BCryptPasswordEncoder();
        jwtService = mock(JwtService.class);
        db = mock(SqlDatabaseClient.class);
        locationStore = mock(RiderLocationStore.class);

        when(jwtService.issueToken(any(UserAccount.class))).thenReturn("jwt-eval-token");
        when(db.execute(any(SqlStatement.class))).thenReturn(new SqlResult(List.of(), List.of(), 1L, null));
        controller = new EvalActorsController(userRepository, passwordEncoder, jwtService, db, locationStore);
    }

    @Test
    @SuppressWarnings("unchecked")
    void provisionsExactEvaluatorContractWithoutExposingPasswords() {
        EvalActorsController.EvalActorsRequest req = new EvalActorsController.EvalActorsRequest(
                2,
                1,
                2,
                new EvalActorsController.NearLocation(22.3072, 73.1812),
                2,
                null
        );

        ResponseEntity<Map<String, Object>> res = controller.provisionActors(req);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Map<String, Object> body = res.getBody();
        assertThat(body).isNotNull().containsOnlyKeys("riders", "restaurants", "customers");

        List<Map<String, Object>> riders = (List<Map<String, Object>>) body.get("riders");
        List<Map<String, Object>> restaurants = (List<Map<String, Object>>) body.get("restaurants");
        List<Map<String, Object>> customers = (List<Map<String, Object>>) body.get("customers");

        assertThat(riders).hasSize(2).allSatisfy(r -> {
            assertThat(r).containsOnlyKeys("id", "token", "capacity");
            assertThat(r.get("token")).isEqualTo("jwt-eval-token");
            assertThat(r.get("capacity")).isEqualTo(2);
            assertThat(r).doesNotContainKey("password");
            assertThat(r).doesNotContainKey("passwordHash");
        });
        assertThat(restaurants).hasSize(1).allSatisfy(r -> {
            assertThat(r).containsOnlyKeys("id", "token");
            assertThat(r.get("token")).isEqualTo("jwt-eval-token");
        });
        assertThat(customers).hasSize(2).allSatisfy(c -> {
            assertThat(c).containsOnlyKeys("id", "token");
            assertThat(c.get("token")).isEqualTo("jwt-eval-token");
        });

        verify(locationStore, org.mockito.Mockito.times(2)).updateLocation(anyString(), anyDouble(), anyDouble());
    }

    @Test
    @SuppressWarnings("unchecked")
    void handlesDefaultNullRequestWithOneActorPerRole() {
        ResponseEntity<Map<String, Object>> res = controller.provisionActors(null);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Map<String, Object> body = res.getBody();
        assertThat(body).isNotNull().containsOnlyKeys("riders", "restaurants", "customers");
        assertThat((List<Map<String, Object>>) body.get("riders")).hasSize(1);
        assertThat((List<Map<String, Object>>) body.get("restaurants")).hasSize(1);
        assertThat((List<Map<String, Object>>) body.get("customers")).hasSize(1);
    }

    @Test
    void continuesGracefullyWhenRedisLocationStoreFails() {
        doThrow(new RuntimeException("redis unavailable"))
                .when(locationStore).updateLocation(anyString(), anyDouble(), anyDouble());

        EvalActorsController.EvalActorsRequest req = new EvalActorsController.EvalActorsRequest(
                1,
                0,
                0,
                new EvalActorsController.NearLocation(28.6139, 77.2090),
                2,
                null
        );

        ResponseEntity<Map<String, Object>> res = controller.provisionActors(req);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void rejectsOutOfRangeNearCoordinates() {
        EvalActorsController.EvalActorsRequest invalid = new EvalActorsController.EvalActorsRequest(
                1,
                1,
                1,
                new EvalActorsController.NearLocation(120.0, 73.0),
                2,
                null
        );

        assertThatThrownBy(() -> controller.provisionActors(invalid))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void rejectsOversizedEvaluatorCount() {
        EvalActorsController.EvalActorsRequest tooMany = new EvalActorsController.EvalActorsRequest(
                100,
                100,
                51,
                new EvalActorsController.NearLocation(22.3072, 73.1812),
                2,
                null
        );

        assertThatThrownBy(() -> controller.provisionActors(tooMany))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    @SuppressWarnings("unchecked")
    void reusesExistingActorIdempotentlyInExplicitActorsBranch() {
        Instant now = Instant.now();
        UserAccount existing = new UserAccount(
                "u-1", "rider@eval.test", passwordEncoder.encode("secret123"),
                "Eval Rider", UserRole.RIDER, null, null, "rider-1", true, now, now);
        when(userRepository.findByEmail("rider@eval.test")).thenReturn(Optional.of(existing));

        ResponseEntity<Map<String, Object>> res = controller.provisionActors(new EvalActorsController.EvalActorsRequest(
                List.of(new EvalActorsController.ActorSpec("rider@eval.test", "secret123", "Eval Rider", "RIDER", "AVAILABLE", 2))
        ));

        verify(userRepository, never()).registerWithProfile(any());
        List<Map<String, Object>> actors = (List<Map<String, Object>>) res.getBody().get("actors");
        assertThat(actors.get(0).get("created")).isEqualTo(false);
        assertThat(actors.get(0).get("riderId")).isEqualTo("rider-1");
        assertThat(actors.get(0)).doesNotContainKey("password");
        assertThat(actors.get(0)).doesNotContainKey("passwordHash");
    }

    @Test
    void rejectsOversizedExplicitActorBatch() {
        List<EvalActorsController.ActorSpec> tooMany = IntStream.range(0, 251)
                .mapToObj(i -> new EvalActorsController.ActorSpec("u" + i + "@example.test", null, "U" + i, "CUSTOMER", null, null))
                .toList();

        assertThatThrownBy(() -> controller.provisionActors(new EvalActorsController.EvalActorsRequest(tooMany)))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
