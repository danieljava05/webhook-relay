package io.webhookrelay.delivery;

import io.webhookrelay.api.ConflictException;
import io.webhookrelay.api.NotFoundException;
import java.sql.Types;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class DeliveryRepository {

    private final JdbcClient jdbc;

    DeliveryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Claims due deliveries in one statement. SKIP LOCKED lets several workers run side by side without
     * waiting on each other or taking the same row. The lease hides a claimed row for a while: if the
     * worker dies, the lease expires and the delivery is picked up again.
     */
    public List<UUID> claimDue(int limit, Duration lease) {
        return jdbc.sql("""
                WITH due AS (
                    SELECT id FROM deliveries
                    WHERE status = 'PENDING'
                      AND next_attempt_at <= now()
                      AND (locked_until IS NULL OR locked_until < now())
                    ORDER BY next_attempt_at
                    LIMIT :limit
                    FOR UPDATE SKIP LOCKED)
                UPDATE deliveries d
                SET locked_until = now() + make_interval(secs => :lease)
                FROM due WHERE d.id = due.id
                RETURNING d.id""")
                .param("limit", limit).param("lease", lease.toMillis() / 1000.0)
                .query(UUID.class).list();
    }

    public List<PendingDelivery> load(List<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT d.id, d.attempts, e.id AS event_id, e.type, e.payload, e.created_at, ep.url, ep.secret
                FROM deliveries d
                JOIN events e ON e.id = d.event_id
                JOIN endpoints ep ON ep.id = d.endpoint_id
                WHERE d.id IN (:ids)""")
                .param("ids", ids)
                .query((rs, n) -> new PendingDelivery(rs.getObject("id", UUID.class), rs.getInt("attempts"),
                        rs.getObject("event_id", UUID.class), rs.getString("type"), rs.getString("payload"),
                        rs.getObject("created_at", java.time.OffsetDateTime.class).toInstant(),
                        rs.getString("url"), rs.getString("secret")))
                .list();
    }

    @Transactional
    public void recordSuccess(UUID id, int attemptsAfter, int statusCode, long durationMs) {
        jdbc.sql("""
                UPDATE deliveries
                SET status = 'DELIVERED', attempts = :attempts, delivered_at = now(), locked_until = NULL,
                    last_status_code = :code, last_error = NULL
                WHERE id = :id""")
                .param("id", id).param("attempts", attemptsAfter).param("code", statusCode).update();
        logAttempt(id, statusCode, null, durationMs);
    }

    /** Schedules the next retry, or moves the delivery to DEAD when the attempts are used up. */
    @Transactional
    public void recordFailure(UUID id, int attemptsAfter, Integer statusCode, String error, long durationMs,
                              boolean dead, Duration delay) {
        jdbc.sql("""
                UPDATE deliveries
                SET status = :status, attempts = :attempts,
                    next_attempt_at = now() + make_interval(secs => :delay),
                    locked_until = NULL, last_status_code = :code, last_error = :error
                WHERE id = :id""")
                .param("id", id).param("status", dead ? "DEAD" : "PENDING").param("attempts", attemptsAfter)
                .param("delay", delay.toMillis() / 1000.0)
                .param("code", statusCode, Types.INTEGER).param("error", error, Types.VARCHAR).update();
        logAttempt(id, statusCode, error, durationMs);
    }

    /** Puts a DEAD or DELIVERED delivery back in the queue with a fresh attempt budget. */
    @Transactional
    public void replay(UUID id) {
        int updated = jdbc.sql("""
                UPDATE deliveries
                SET status = 'PENDING', attempts = 0, next_attempt_at = now(), locked_until = NULL,
                    last_error = NULL, delivered_at = NULL
                WHERE id = :id AND status IN ('DEAD', 'DELIVERED')""")
                .param("id", id).update();
        if (updated == 0) {
            boolean exists = jdbc.sql("SELECT count(*) FROM deliveries WHERE id = :id")
                    .param("id", id).query(Integer.class).single() > 0;
            if (!exists) {
                throw new NotFoundException("No such delivery.");
            }
            throw new ConflictException("The delivery is still pending.");
        }
    }

    private void logAttempt(UUID id, Integer statusCode, String error, long durationMs) {
        jdbc.sql("""
                INSERT INTO delivery_attempts (delivery_id, status_code, error, duration_ms)
                VALUES (:id, :code, :error, :ms)""")
                .param("id", id).param("code", statusCode, Types.INTEGER)
                .param("error", error, Types.VARCHAR).param("ms", (int) Math.min(durationMs, Integer.MAX_VALUE)).update();
    }
}
