package com.tomatolive.admin;

import com.tomatolive.support.DelayClassificationService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Admin operations endpoint for reviewing and triggering evidence-backed delay classifications.
 */
@RestController
@RequestMapping("/api/v1/admin/delays")
@PreAuthorize("hasRole('ADMIN')")
public class AdminDelayController {

    private final DelayClassificationService delayClassifier;

    public AdminDelayController(DelayClassificationService delayClassifier) {
        this.delayClassifier = delayClassifier;
    }

    @GetMapping
    public List<Map<String, Object>> listRecentDelays(@RequestParam(defaultValue = "50") int limit) {
        return delayClassifier.listRecentClassifications(limit);
    }

    @PostMapping("/{orderId}/classify")
    public DelayClassificationService.DelayClassificationResult classifyOrder(@PathVariable String orderId) {
        try {
            return delayClassifier.classifyAndPersist(orderId, Instant.now());
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
        }
    }
}
