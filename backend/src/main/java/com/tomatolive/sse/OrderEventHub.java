package com.tomatolive.sse;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Memory-safe Server-Sent Events (SSE) hub for real-time order tracking.
 *
 * Guarantees:
 *   - Supports multiple concurrent subscribers tracking the same or different orders.
 *   - Cleans up emitters on completion, timeout, error, or failed send (no memory leaks).
 *   - Emits periodic heartbeat events so dropped clients are detected and browsers reconnect cleanly.
 *   - Implements exact Phase 6 SSE event contracts: location, status, eta, delivery_update.
 */
@Component
public class OrderEventHub {

    private static final Logger log = LoggerFactory.getLogger(OrderEventHub.class);
    private static final long EMITTER_TIMEOUT_MS = 30L * 60L * 1000L; // 30 minutes

    private final Map<String, List<SseEmitter>> emittersByOrder = new ConcurrentHashMap<>();
    private final AtomicLong eventSequence = new AtomicLong(0);

    public SseEmitter subscribe(String orderId) {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        emittersByOrder.computeIfAbsent(orderId, k -> new CopyOnWriteArrayList<>()).add(emitter);

        Runnable cleanup = () -> removeEmitter(orderId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());

        sendQuietly(orderId, emitter, "connected", Map.of(
                "orderId", orderId,
                "timestamp", Instant.now().toString()
        ));
        return emitter;
    }

    public void publish(String orderId, String eventName, Object payload) {
        List<SseEmitter> listeners = emittersByOrder.get(orderId);
        if (listeners == null || listeners.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : listeners) {
            sendQuietly(orderId, emitter, eventName, payload);
        }
    }

    public void sendDirect(String orderId, SseEmitter emitter, String eventName, Object payload) {
        sendQuietly(orderId, emitter, eventName, payload);
    }

    public void publishLocation(String orderId, double lat, double lng, Instant updatedAt) {
        publish(orderId, "location", Map.of(
                "lat", lat,
                "lng", lng,
                "updatedAt", updatedAt.toString()
        ));
    }

    public void publishStatus(String orderId, String status) {
        publish(orderId, "status", Map.of("status", status));
    }

    public void publishEta(String orderId, int minutes, double distanceKm, String distanceType) {
        publish(orderId, "eta", Map.of(
                "minutes", minutes,
                "distanceKm", distanceKm,
                "distanceType", distanceType == null ? "STRAIGHT_LINE_HAVERSINE" : distanceType
        ));
    }

    public void publishDeliveryUpdate(String orderId, String message) {
        publish(orderId, "delivery_update", Map.of(
                "message", message,
                "timestamp", Instant.now().toString()
        ));
    }

    @Scheduled(fixedDelayString = "${tomato.sse.heartbeat-ms:20000}")
    public int sendHeartbeats() {
        if (emittersByOrder.isEmpty()) {
            return 0;
        }
        String nowIso = Instant.now().toString();
        int sent = 0;
        for (Map.Entry<String, List<SseEmitter>> entry : emittersByOrder.entrySet()) {
            String orderId = entry.getKey();
            for (SseEmitter emitter : entry.getValue()) {
                if (sendQuietly(orderId, emitter, "heartbeat", Map.of("timestamp", nowIso))) {
                    sent++;
                }
            }
        }
        return sent;
    }

    public int activeSubscribers(String orderId) {
        List<SseEmitter> listeners = emittersByOrder.get(orderId);
        return listeners == null ? 0 : listeners.size();
    }

    public int totalActiveSubscribers() {
        return emittersByOrder.values().stream().mapToInt(List::size).sum();
    }

    private boolean sendQuietly(String orderId, SseEmitter emitter, String eventName, Object payload) {
        try {
            long seq = eventSequence.incrementAndGet();
            emitter.send(SseEmitter.event()
                    .name(eventName)
                    .id(orderId + "-" + seq)
                    .reconnectTime(3000L)
                    .data(payload));
            return true;
        } catch (IOException | IllegalStateException ex) {
            log.debug("Removing disconnected SSE subscriber for order {}: {}", orderId, ex.getMessage());
            removeEmitter(orderId, emitter);
            return false;
        }
    }

    private void removeEmitter(String orderId, SseEmitter emitter) {
        List<SseEmitter> listeners = emittersByOrder.get(orderId);
        if (listeners != null) {
            listeners.remove(emitter);
            if (listeners.isEmpty()) {
                emittersByOrder.remove(orderId, listeners);
            }
        }
    }
}
