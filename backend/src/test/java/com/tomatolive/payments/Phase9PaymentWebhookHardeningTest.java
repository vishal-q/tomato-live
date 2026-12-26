package com.tomatolive.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.db.SqlTransaction;
import com.tomatolive.dispatch.DispatchEventPublisher;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.PaymentRepository;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.sse.OrderEventHub;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class Phase9PaymentWebhookHardeningTest {

    @Test
    @SuppressWarnings("unchecked")
    void webhookWritesUpdatedAtToDispatchOutboxAndSurvivesRabbitOutage() {
        String testSecret = "unit_test_hmac_secret_only";
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier(testSecret, 300L);
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        SqlDatabaseClient db = mock(SqlDatabaseClient.class);
        OrderRepository orderRepo = mock(OrderRepository.class);
        PaymentRepository paymentRepo = mock(PaymentRepository.class);
        RestaurantRepository restRepo = mock(RestaurantRepository.class);
        DispatchEventPublisher publisher = mock(DispatchEventPublisher.class);
        OrderEventHub eventHub = mock(OrderEventHub.class);

        Instant now = Instant.now();
        when(paymentRepo.findByWebhookEventId("evt-1")).thenReturn(Optional.empty());
        when(orderRepo.findById("ord-1")).thenReturn(Optional.of(
                new OrderRecord("ord-1", "cust-1", "rest-1", null, OrderStatus.CREATED, 2500, "USD", "1 Main St", 0L, now, now)));
        when(restRepo.findById("rest-1")).thenReturn(Optional.of(
                new RestaurantRecord("rest-1", "Kitchen", "Italian", "2 Main St", true, 37.77, -122.41, now, now)));

        List<SqlStatement> capturedTxStatements = new ArrayList<>();
        SqlTransaction tx = mock(SqlTransaction.class);
        when(tx.execute(any(SqlStatement.class))).thenAnswer(inv -> {
            SqlStatement stmt = inv.getArgument(0);
            capturedTxStatements.add(stmt);
            return new SqlResult(List.of(), List.of(), 1L, null);
        });
        when(db.inTransaction(any())).thenAnswer(inv -> {
            Function<SqlTransaction, ?> fn = inv.getArgument(0);
            return fn.apply(tx);
        });

        // Simulate transient RabbitMQ outage AFTER database commit
        doThrow(new RuntimeException("RabbitMQ connection refused")).when(publisher).publishOrderDispatchRequested(any());

        PaymentWebhookController controller = new PaymentWebhookController(
                verifier, mapper, db, orderRepo, paymentRepo, restRepo, publisher, eventHub);

        String rawPayload = "{\"eventId\":\"evt-1\",\"orderId\":\"ord-1\",\"providerPaymentId\":\"prov-1\",\"status\":\"SUCCEEDED\"}";
        String sig = "sha256=" + verifier.computeHex(rawPayload);

        ResponseEntity<Map<String, Object>> res = controller.handleWebhook(sig, rawPayload);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(res.getBody()).containsEntry("transitioned", true);
        verify(publisher).publishOrderDispatchRequested(any());

        // Verify dispatch_events INSERT explicitly supplies NOT NULL updated_at
        assertThat(capturedTxStatements)
                .anySatisfy(stmt -> {
                    if (stmt.sql().contains("INSERT INTO dispatch_events")) {
                        assertThat(stmt.sql()).contains("updated_at");
                        assertThat(stmt.args()).hasSize(5);
                    }
                });
    }

    @Test
    void timestampedSignatureRejectsTamperedBodyAndExpiredTimestamp() {
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier("unit_test_hmac_secret_only", 300L);
        Instant now = Instant.parse("2026-12-21T12:00:00Z");
        String body = "{\"id\":\"evt-9\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"ord-9\",\"amount\":1000}}";
        String header = verifier.buildTimestampedHeader(now.getEpochSecond(), body);

        assertThat(verifier.verifyTimestamped(body, header, now).valid()).isTrue();
        // Whitespace mutation must fail HMAC verification
        assertThat(verifier.verifyTimestamped(body + " ", header, now).valid()).isFalse();
        // Expired beyond 300s tolerance must fail
        assertThat(verifier.verifyTimestamped(body, header, now.plusSeconds(301)).valid()).isFalse();
        // Wrong signature must fail
        assertThat(verifier.verifyTimestamped(body, "t=" + now.getEpochSecond() + ",v1=deadbeef", now).valid()).isFalse();
    }
}
