package com.tomatolive.support;

import com.tomatolive.security.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Phase 7 AI Customer Support endpoint: POST /api/support/ask.
 * Authenticates via JWT, derives caller identity from principal, enforces ownership & rate limiting.
 */
@RestController
@RequestMapping("/api/support")
public class SupportController {

    private final SupportService supportService;

    public SupportController(SupportService supportService) {
        this.supportService = supportService;
    }

    @PostMapping("/ask")
    public SupportService.SupportResponse askSupport(
            @AuthenticationPrincipal AuthenticatedUser user,
            @Valid @RequestBody SupportAskRequest request
    ) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        String question = request.question() != null && !request.question().isBlank()
                ? request.question()
                : request.message();
        if (question == null || question.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "question is required");
        }
        return supportService.ask(user, question, request.orderId());
    }

    public record SupportAskRequest(
            @Size(max = 500) String question,
            @Size(max = 500) String message,
            @Size(max = 120) String orderId
    ) {}
}
