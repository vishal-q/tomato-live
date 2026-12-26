package com.tomatolive.payments;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.UserRole;
import com.tomatolive.security.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Phase 3 Payment & Webhook APIs:
 *   - POST /api/payments/webhook        (raw body HMAC-SHA256 via X-Signature: t=<unix>,v1=<hex>)
 *   - POST /api/payments/initiate       (creates/retries PENDING payment for an order)
 *   - GET  /api/payments/order/{orderId}(payment details + transaction ledger)
 *   - GET  /api/payments/history        (authenticated caller's payment history)
 *   - POST /api/payments/mock/simulate  (dev/test mock provider signing & sending real webhook server-side)
 */
@RestController
@RequestMapping("/api/payments")
public class Phase3PaymentController {

    private final Phase3PaymentService paymentService;
    private final WebhookSignatureVerifier signatureVerifier;
    private final SqlDatabaseClient db;
    private final ObjectMapper objectMapper;
    private final boolean mockProviderEnabled;

    public Phase3PaymentController(
            Phase3PaymentService paymentService,
            WebhookSignatureVerifier signatureVerifier,
            SqlDatabaseClient db,
            ObjectMapper objectMapper,
            @Value("${tomato.payments.mock-provider-enabled:true}") boolean mockProviderEnabled
    ) {
        this.paymentService = paymentService;
        this.signatureVerifier = signatureVerifier;
        this.db = db;
        this.objectMapper = objectMapper;
        this.mockProviderEnabled = mockProviderEnabled;
    }

    /**
     * Exact evaluation contract endpoint.
     * Reads raw request bytes directly so JSON formatting/whitespace is NEVER altered before HMAC verification.
     */
    @PostMapping("/webhook")
    public ResponseEntity<Phase3PaymentService.WebhookOutcome> handleWebhook(
            @RequestHeader(value = "X-Signature", required = false) String xSignature,
            @RequestBody byte[] rawBodyBytes
    ) {
        String rawBody = new String(rawBodyBytes, StandardCharsets.UTF_8);
        Phase3PaymentService.WebhookOutcome outcome = paymentService.processWebhook(rawBody, xSignature, Instant.now());
        return ResponseEntity.ok(outcome);
    }

    @PostMapping("/initiate")
    public ResponseEntity<Phase3PaymentService.InitiatePaymentResult> initiate(
            @AuthenticationPrincipal AuthenticatedUser user,
            @Valid @RequestBody InitiateRequest request
    ) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        String customerId = user.customerId() != null ? user.customerId() : user.userId();
        boolean isAdmin = user.role() == UserRole.ADMIN;
        return ResponseEntity.ok(paymentService.initiatePayment(request.orderId(), customerId, isAdmin, Instant.now()));
    }

    @GetMapping("/order/{orderId}")
    public Map<String, Object> getOrderPayment(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String orderId
    ) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        String customerId = user.customerId() != null ? user.customerId() : user.userId();
        return paymentService.getPaymentDetailsForOrder(
                orderId, customerId, user.restaurantId(), user.role() == UserRole.ADMIN);
    }

    @GetMapping("/history")
    public List<Map<String, Object>> listHistory(@AuthenticationPrincipal AuthenticatedUser user) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        String customerId = user.customerId() != null ? user.customerId() : user.userId();
        return paymentService.listCustomerPaymentHistory(customerId, user.role() == UserRole.ADMIN);
    }

    /**
     * Local/dev mock provider trigger.
     * NEVER exposes PAYMENT_WEBHOOK_SECRET to the frontend: it constructs the exact JSON webhook body
     * server-side, signs it with X-Signature: t=<unix>,v1=<hex>, and routes it through the exact same
     * Phase3PaymentService.processWebhook verification and transaction pipeline.
     */
    @PostMapping("/mock/simulate")
    public ResponseEntity<Phase3PaymentService.WebhookOutcome> simulateMockProvider(
            @AuthenticationPrincipal AuthenticatedUser user,
            @Valid @RequestBody MockSimulateRequest request
    ) {
        if (!mockProviderEnabled) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Mock payment provider is disabled");
        }
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }

        String callerCustomerId = user.customerId() != null ? user.customerId() : user.userId();
        boolean isAdmin = user.role() == UserRole.ADMIN;

        SqlRow orderRow = db.execute(SqlStatement.of(
                "SELECT id, customer_id, total_cents FROM orders WHERE id = ?",
                SqlParameter.text(request.orderId())
        )).firstRow().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));

        if (!isAdmin && !orderRow.getString("customer_id").equals(callerCustomerId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Order belongs to another customer");
        }

        // Ensure a PENDING payment record exists (also supports retry from FAILED)
        paymentService.initiatePayment(request.orderId(), callerCustomerId, isAdmin, Instant.now());

        String normalizedOutcome = request.outcome() == null ? "SUCCESS" : request.outcome().trim().toUpperCase();
        String eventType = switch (normalizedOutcome) {
            case "SUCCESS", "SUCCEEDED" -> "payment.succeeded";
            case "FAILED", "FAIL" -> "payment.failed";
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "outcome must be SUCCESS or FAILED");
        };

        String eventId = "mock-evt-" + UUID.randomUUID();
        long amount = orderRow.getLong("total_cents");
        String rawPayload;
        try {
            rawPayload = objectMapper.writeValueAsString(Map.of(
                    "id", eventId,
                    "type", eventType,
                    "data", Map.of(
                            "order_id", request.orderId(),
                            "amount", amount
                    )
            ));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize mock webhook payload", ex);
        }

        Instant now = Instant.now();
        String signatureHeader = signatureVerifier.buildTimestampedHeader(now.getEpochSecond(), rawPayload);
        Phase3PaymentService.WebhookOutcome outcome = paymentService.processWebhook(rawPayload, signatureHeader, now);
        return ResponseEntity.ok(outcome);
    }

    public record InitiateRequest(@NotBlank String orderId) {}

    public record MockSimulateRequest(@NotBlank String orderId, String outcome) {}
}
