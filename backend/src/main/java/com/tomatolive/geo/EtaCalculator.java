package com.tomatolive.geo;

import org.springframework.stereotype.Service;

/**
 * Deterministic Haversine distance and ETA calculator used by REST ETA endpoints and SSE updates.
 */
@Service
public class EtaCalculator {

    private static final double EARTH_RADIUS_KM = 6371.0;
    private static final double AVG_URBAN_SPEED_KMH = 22.0;
    private static final int PREP_BUFFER_MINUTES = 4;

    public double distanceKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return Math.round(EARTH_RADIUS_KM * c * 100.0) / 100.0;
    }

    public EtaEstimate estimate(double riderLat, double riderLon, double targetLat, double targetLon, boolean includePrepBuffer) {
        double km = distanceKm(riderLat, riderLon, targetLat, targetLon);
        int travelMinutes = (int) Math.max(1, Math.ceil((km / AVG_URBAN_SPEED_KMH) * 60.0));
        int totalMinutes = includePrepBuffer ? travelMinutes + PREP_BUFFER_MINUTES : travelMinutes;
        return new EtaEstimate(km, totalMinutes);
    }

    public record EtaEstimate(double distanceKm, int etaMinutes) {}
}
