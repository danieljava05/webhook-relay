package io.webhookrelay.event;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.webhookrelay.api.ConflictException;
import io.webhookrelay.api.NotFoundException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EventService {

    public record PublishResult(UUID eventId, int deliveries, boolean duplicate) {
    }

    public record DeliveryView(UUID id, UUID endpointId, String status, int attempts,
                               Integer lastStatusCode, String lastError) {
    }

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    EventService(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /**
     * Stores the event and one pending delivery per subscribed endpoint in a single transaction, so an
     * accepted event can never be lost between "accepted" and "queued". The same idempotency key returns
     * the original event instead of creating a second one.
     */
    @Transactional
    public PublishResult publish(String type, JsonNode data, String idempotencyKey) {
        String payload;
        try {
            payload = mapper.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("data is not valid JSON", e);
        }
        UUID id = UUID.randomUUID();
        int inserted = jdbc.sql("""
                INSERT INTO events (id, type, payload, idempotency_key)
                VALUES (:id, :type, :payload, :key)
                ON CONFLICT (idempotency_key) DO NOTHING""")
                .param("id", id).param("type", type).param("payload", payload)
                .param("key", idempotencyKey, java.sql.Types.VARCHAR).update();

        if (inserted == 0) {
            var existing = jdbc.sql("SELECT id, type, payload FROM events WHERE idempotency_key = :key")
                    .param("key", idempotencyKey)
                    .query((rs, n) -> new Object[]{rs.getObject("id", UUID.class), rs.getString("type"), rs.getString("payload")})
                    .single();
            if (!existing[1].equals(type) || !existing[2].equals(payload)) {
                throw new ConflictException("This Idempotency-Key was already used with a different request.");
            }
            UUID existingId = (UUID) existing[0];
            int count = jdbc.sql("SELECT count(*) FROM deliveries WHERE event_id = :id")
                    .param("id", existingId).query(Integer.class).single();
            return new PublishResult(existingId, count, true);
        }

        int deliveries = jdbc.sql("""
                INSERT INTO deliveries (id, event_id, endpoint_id, status, next_attempt_at)
                SELECT gen_random_uuid(), :event, ep.id, 'PENDING', now()
                FROM endpoints ep
                WHERE ep.active
                  AND (ep.event_types = '*'
                       OR position(',' || :type || ',' in ',' || ep.event_types || ',') > 0)""")
                .param("event", id).param("type", type).update();
        return new PublishResult(id, deliveries, false);
    }

    public List<DeliveryView> deliveries(UUID eventId) {
        boolean exists = jdbc.sql("SELECT count(*) FROM events WHERE id = :id")
                .param("id", eventId).query(Integer.class).single() > 0;
        if (!exists) {
            throw new NotFoundException("No such event.");
        }
        return jdbc.sql("""
                SELECT id, endpoint_id, status, attempts, last_status_code, last_error
                FROM deliveries WHERE event_id = :id ORDER BY created_at, id""")
                .param("id", eventId)
                .query((rs, n) -> new DeliveryView(rs.getObject("id", UUID.class), rs.getObject("endpoint_id", UUID.class),
                        rs.getString("status"), rs.getInt("attempts"),
                        rs.getObject("last_status_code", Integer.class), rs.getString("last_error")))
                .list();
    }
}
