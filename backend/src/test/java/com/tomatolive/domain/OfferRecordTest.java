package com.tomatolive.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;

class OfferRecordTest {

    @Test
    void computesPercentDiscountWithCapAndMinimumThreshold() {
        Instant now = Instant.now();
        OfferRecord offer = new OfferRecord(
                "off-1", "TOMATO20", "20% off", "desc", "PERCENT", 20,
                1500, 1000L, 100, 0, true,
                now.minus(1, ChronoUnit.DAYS), now.plus(1, ChronoUnit.DAYS),
                0, now, now
        );

        assertThat(offer.computeDiscountCents(1000, now)).isEqualTo(0L);
        assertThat(offer.computeDiscountCents(2000, now)).isEqualTo(400L);
        assertThat(offer.computeDiscountCents(10000, now)).isEqualTo(1000L);
    }

    @Test
    void returnsZeroWhenUsageLimitReached() {
        Instant now = Instant.now();
        OfferRecord exhausted = new OfferRecord(
                "off-2", "DONE", "Expired", "desc", "FIXED_CENTS", 500,
                0, null, 10, 10, true,
                now.minus(1, ChronoUnit.DAYS), now.plus(1, ChronoUnit.DAYS),
                1, now, now
        );

        assertThat(exhausted.computeDiscountCents(2000, now)).isEqualTo(0L);
    }
}
