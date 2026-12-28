package io.webhookrelay.delivery;

import java.time.Instant;
import java.util.UUID;

/** Everything needed to send one delivery. */
public record PendingDelivery(UUID id, int attempts, UUID eventId, String type, String payload,
                              Instant eventCreatedAt, String url, String secret) {

    /**
     * The exact bytes sent. Built only from stored values, so every retry sends an identical body and
     * a receiver can deduplicate on the id.
     */
    public String body() {
        return "{\"id\":\"" + eventId + "\",\"type\":\"" + type + "\",\"createdAt\":\""
                + java.time.format.DateTimeFormatter.ISO_INSTANT.format(eventCreatedAt)
                + "\",\"data\":" + payload + "}";
    }
}
