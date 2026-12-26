package com.tomatolive.dispatch;

import com.tomatolive.domain.DispatchOfferRecord;
import com.tomatolive.security.AuthenticatedUser;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/dispatch/offers")
public class DispatchOfferController {

    private final DispatchOfferService offerService;

    public DispatchOfferController(DispatchOfferService offerService) {
        this.offerService = offerService;
    }

    @GetMapping("/pending")
    public List<DispatchOfferRecord> pendingOffers(@AuthenticationPrincipal AuthenticatedUser user) {
        String riderId = requireRiderId(user);
        return offerService.findPendingForRider(riderId, Instant.now());
    }

    @PostMapping("/{offerId}/accept")
    public Map<String, Object> acceptOffer(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String offerId
    ) {
        String riderId = requireRiderId(user);
        DispatchOfferService.OfferActionResult result = offerService.acceptOffer(offerId, riderId, Instant.now());
        if (!result.accepted()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, result.reason());
        }
        return Map.of(
                "accepted", true,
                "offerId", result.offerId(),
                "orderId", result.orderId(),
                "assignmentId", result.assignmentId(),
                "status", "ASSIGNED"
        );
    }

    @PostMapping("/{offerId}/reject")
    public Map<String, Object> rejectOffer(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String offerId
    ) {
        String riderId = requireRiderId(user);
        boolean rejected = offerService.rejectOffer(offerId, riderId, Instant.now());
        if (!rejected) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Offer cannot be rejected (already processed or expired)");
        }
        return Map.of("rejected", true, "offerId", offerId, "status", "REJECTED");
    }

    private String requireRiderId(AuthenticatedUser user) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (user.riderId() == null || user.riderId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Rider profile required");
        }
        return user.riderId();
    }
}
