package com.tomatolive.geo;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EtaCalculatorTest {

    private final EtaCalculator calculator = new EtaCalculator();

    @Test
    void computesZeroDistanceAndMinimumMinutesForIdenticalPoints() {
        EtaCalculator.EtaEstimate est = calculator.estimate(37.7749, -122.4194, 37.7749, -122.4194, false);
        assertThat(est.distanceKm()).isEqualTo(0.0);
        assertThat(est.etaMinutes()).isEqualTo(1);

        EtaCalculator.EtaEstimate withPrep = calculator.estimate(37.7749, -122.4194, 37.7749, -122.4194, true);
        assertThat(withPrep.etaMinutes()).isEqualTo(5);
    }

    @Test
    void computesRealisticUrbanDistanceAndEtaAcrossSanFrancisco() {
        // Ferry Building to Golden Gate Park (~6.7 km)
        EtaCalculator.EtaEstimate est = calculator.estimate(37.7955, -122.3937, 37.7694, -122.4862, true);
        assertThat(est.distanceKm()).isBetween(7.0, 9.5);
        assertThat(est.etaMinutes()).isBetween(20, 35);
    }
}
