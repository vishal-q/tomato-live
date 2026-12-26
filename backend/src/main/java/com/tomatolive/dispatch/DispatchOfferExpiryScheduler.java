package com.tomatolive.dispatch;

import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically expires 30-second dispatch offers, releases tentative rider capacity,
 * and re-enqueues dispatch for the next nearest available rider.
 */
@Component
public class DispatchOfferExpiryScheduler {

    private static final Logger log = LoggerFactory.getLogger(DispatchOfferExpiryScheduler.class);
    private final DispatchOfferService offerService;

    public DispatchOfferExpiryScheduler(DispatchOfferService offerService) {
        this.offerService = offerService;
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.expiry-check-ms:5000}")
    public int sweepExpiredOffers() {
        try {
            int expired = offerService.expirePendingOffers(Instant.now());
            if (expired > 0) {
                log.info("Expired {} stale 30-second dispatch offer(s)", expired);
            }
            return expired;
        } catch (RuntimeException ex) {
            return 0;
        }
    }
}
