package io.webhookrelay;

import static org.assertj.core.api.Assertions.assertThat;

import io.webhookrelay.delivery.DeliveryRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Worker is switched off so the test drives the claim step itself. Private targets are refused (the default). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "relay.api-key=test-key",
        "relay.worker.enabled=false"})
class ClaimAndSecurityIntegrationTest extends PostgresIntegrationTest {

    @Autowired DeliveryRepository deliveries;
    @Autowired JdbcClient jdbc;
    @Autowired TestRestTemplate rest;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE delivery_attempts, deliveries, events, endpoints CASCADE").update();
    }

    private void seed(int count) {
        UUID endpoint = UUID.randomUUID();
        jdbc.sql("INSERT INTO endpoints (id, url, secret, event_types) VALUES (:id, 'http://example.com/h', 's', '*')")
                .param("id", endpoint).update();
        jdbc.sql("INSERT INTO events (id, type, payload) SELECT gen_random_uuid(), 't.e', '{}' FROM generate_series(1, :n)")
                .param("n", count).update();
        jdbc.sql("""
                INSERT INTO deliveries (id, event_id, endpoint_id, status, next_attempt_at)
                SELECT gen_random_uuid(), e.id, :ep, 'PENDING', now() FROM events e""")
                .param("ep", endpoint).update();
    }

    @Test
    void concurrentWorkersNeverClaimTheSameDeliveryTwice() throws Exception {
        seed(120);
        int workers = 8;
        var claimed = new ConcurrentLinkedQueue<UUID>();
        var start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < workers; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                List<UUID> batch;
                do {
                    batch = deliveries.claimDue(7, Duration.ofSeconds(60));
                    claimed.addAll(batch);
                } while (!batch.isEmpty());
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get();
        }
        pool.shutdown();

        assertThat(claimed).hasSize(120);
        assertThat(claimed.stream().distinct().count()).isEqualTo(120);
    }

    @Test
    void aClaimedDeliveryStaysHiddenUntilItsLeaseExpires() {
        seed(1);
        var first = deliveries.claimDue(10, Duration.ofSeconds(60));
        assertThat(first).hasSize(1);
        assertThat(deliveries.claimDue(10, Duration.ofSeconds(60))).isEmpty();

        // A worker that crashed leaves an expired lease behind.
        jdbc.sql("UPDATE deliveries SET locked_until = now() - interval '1 second'").update();
        assertThat(deliveries.claimDue(10, Duration.ofSeconds(60))).containsExactlyElementsOf(first);
    }

    @Test
    void theApiRejectsRequestsWithoutTheKey() {
        var response = rest.getForEntity("/api/v1/endpoints", String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(401);

        var h = new HttpHeaders();
        h.set("X-Api-Key", "wrong");
        var wrong = rest.exchange("/api/v1/endpoints", HttpMethod.GET, new HttpEntity<>(h), String.class);
        assertThat(wrong.getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void healthStaysOpenWithoutTheKey() {
        assertThat(rest.getForEntity("/actuator/health", String.class).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void anEndpointPointingAtAPrivateAddressIsRefused() {
        var h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("X-Api-Key", "test-key");
        var response = rest.exchange("/api/v1/endpoints", HttpMethod.POST,
                new HttpEntity<>("{\"url\":\"http://169.254.169.254/latest\",\"eventTypes\":[\"*\"]}", h), String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(422);
    }
}
