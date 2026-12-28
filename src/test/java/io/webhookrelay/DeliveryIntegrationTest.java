package io.webhookrelay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.webhookrelay.signing.Signer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "relay.api-key=test-key",
        "relay.delivery.allow-private-targets=true",
        "relay.delivery.base-delay=50ms",
        "relay.delivery.max-delay=200ms",
        "relay.delivery.max-attempts=4",
        "relay.worker.poll-millis=100"})
class DeliveryIntegrationTest extends PostgresIntegrationTest {

    @Autowired TestRestTemplate rest;
    @Autowired JdbcClient jdbc;

    private TestReceiver receiver;

    @BeforeEach
    void setUp() throws Exception {
        jdbc.sql("TRUNCATE delivery_attempts, deliveries, events, endpoints CASCADE").update();
        receiver = new TestReceiver();
    }

    @AfterEach
    void tearDown() {
        receiver.close();
    }

    @Test
    void deliversASignedEnvelopeToASubscribedEndpoint() {
        var endpoint = createEndpoint(receiver.url(), "payment.succeeded");
        var published = publish("payment.succeeded", "{\"amount\":5000}", null);
        String eventId = (String) published.get("eventId");

        awaitStatus(eventId, "DELIVERED");

        assertThat(receiver.received).hasSize(1);
        var request = receiver.received.get(0);
        assertThat(Signer.verify((String) endpoint.get("secret"), request.signature(), request.body(),
                Duration.ofMinutes(5), Instant.now())).isTrue();
        assertThat(request.body()).contains("\"id\":\"" + eventId + "\"").contains("\"data\":{\"amount\":5000}");
        assertThat(request.webhookId()).isEqualTo(eventId);
        assertThat(request.attempt()).isEqualTo("1");
    }

    @Test
    void doesNotDeliverEventsTheEndpointDidNotSubscribeTo() throws Exception {
        createEndpoint(receiver.url(), "refund.created");
        var published = publish("payment.succeeded", "{}", null);

        assertThat(published.get("deliveries")).isEqualTo(0);
        Thread.sleep(500);
        assertThat(receiver.received).isEmpty();
    }

    @Test
    void aWildcardEndpointReceivesEveryEventType() {
        createEndpoint(receiver.url(), "*");
        var published = publish("anything.at.all", "{}", null);
        awaitStatus((String) published.get("eventId"), "DELIVERED");
        assertThat(receiver.received).hasSize(1);
    }

    @Test
    void retriesWithTheSameBodyUntilTheReceiverRecovers() {
        receiver.status = n -> n < 3 ? 500 : 200;
        createEndpoint(receiver.url(), "payment.succeeded");
        var published = publish("payment.succeeded", "{\"amount\":1}", null);
        String eventId = (String) published.get("eventId");

        awaitStatus(eventId, "DELIVERED");

        var delivery = deliveries(eventId).get(0);
        assertThat(delivery.get("attempts")).isEqualTo(3);
        assertThat(receiver.received).hasSize(3);
        assertThat(receiver.received.stream().map(TestReceiver.Received::body).distinct()).hasSize(1);
        assertThat(receiver.received.stream().map(TestReceiver.Received::attempt)).containsExactly("1", "2", "3");
    }

    @Test
    void movesToDeadAfterTheLastAttemptAndCanBeReplayed() {
        receiver.status = n -> 500;
        createEndpoint(receiver.url(), "payment.succeeded");
        var published = publish("payment.succeeded", "{}", null);
        String eventId = (String) published.get("eventId");

        awaitStatus(eventId, "DEAD");
        var dead = deliveries(eventId).get(0);
        assertThat(dead.get("attempts")).isEqualTo(4);
        assertThat(dead.get("lastStatusCode")).isEqualTo(500);
        assertThat(receiver.received).hasSize(4);

        receiver.status = n -> 200;
        var replay = rest.exchange("/api/v1/deliveries/" + dead.get("id") + "/replay", HttpMethod.POST,
                new HttpEntity<>(headers()), new ParameterizedTypeReference<Map<String, Object>>() { });
        assertThat(replay.getStatusCode().value()).isEqualTo(202);

        awaitStatus(eventId, "DELIVERED");
        assertThat(receiver.received).hasSize(5);
    }

    @Test
    void anUnreachableEndpointIsRetriedAndFinallyDeadLettered() throws Exception {
        String closedUrl;
        try (var closed = new TestReceiver()) {
            closedUrl = closed.url();
        }
        createEndpoint(closedUrl, "payment.succeeded");
        var published = publish("payment.succeeded", "{}", null);
        String eventId = (String) published.get("eventId");

        awaitStatus(eventId, "DEAD");
        var dead = deliveries(eventId).get(0);
        assertThat(dead.get("lastStatusCode")).isNull();
        assertThat((String) dead.get("lastError")).isNotBlank();
        assertThat(jdbc.sql("SELECT count(*) FROM delivery_attempts").query(Integer.class).single()).isEqualTo(4);
    }

    @Test
    void theSameIdempotencyKeyCreatesOnlyOneEventAndOneDelivery() throws Exception {
        createEndpoint(receiver.url(), "payment.succeeded");
        var first = publish("payment.succeeded", "{\"amount\":7}", "order-42");
        var second = publish("payment.succeeded", "{\"amount\":7}", "order-42");

        assertThat(second.get("eventId")).isEqualTo(first.get("eventId"));
        assertThat(first.get("duplicate")).isEqualTo(false);
        assertThat(second.get("duplicate")).isEqualTo(true);

        awaitStatus((String) first.get("eventId"), "DELIVERED");
        Thread.sleep(400);
        assertThat(receiver.received).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM events").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void reusingAnIdempotencyKeyWithADifferentBodyIsRefused() {
        createEndpoint(receiver.url(), "payment.succeeded");
        publish("payment.succeeded", "{\"amount\":7}", "order-43");
        var response = rest.exchange("/api/v1/events", HttpMethod.POST,
                new HttpEntity<>("{\"type\":\"payment.succeeded\",\"data\":{\"amount\":8}}", headers("order-43")),
                String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(409);
    }

    // ---- helpers ----

    private HttpHeaders headers() {
        return headers(null);
    }

    private HttpHeaders headers(String idempotencyKey) {
        var h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("X-Api-Key", "test-key");
        if (idempotencyKey != null) {
            h.set("Idempotency-Key", idempotencyKey);
        }
        return h;
    }

    private Map<String, Object> createEndpoint(String url, String... types) {
        String typeList = String.join("\",\"", types);
        var response = rest.exchange("/api/v1/endpoints", HttpMethod.POST,
                new HttpEntity<>("{\"url\":\"" + url + "\",\"eventTypes\":[\"" + typeList + "\"]}", headers()),
                new ParameterizedTypeReference<Map<String, Object>>() { });
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        return response.getBody();
    }

    private Map<String, Object> publish(String type, String dataJson, String idempotencyKey) {
        var response = rest.exchange("/api/v1/events", HttpMethod.POST,
                new HttpEntity<>("{\"type\":\"" + type + "\",\"data\":" + dataJson + "}", headers(idempotencyKey)),
                new ParameterizedTypeReference<Map<String, Object>>() { });
        assertThat(response.getStatusCode().value()).isEqualTo(202);
        return response.getBody();
    }

    private List<Map<String, Object>> deliveries(String eventId) {
        return rest.exchange("/api/v1/events/" + eventId + "/deliveries", HttpMethod.GET,
                new HttpEntity<>(headers()), new ParameterizedTypeReference<List<Map<String, Object>>>() { }).getBody();
    }

    private void awaitStatus(String eventId, String status) {
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(100)).untilAsserted(() ->
                assertThat(deliveries(eventId)).isNotEmpty().allSatisfy(d -> assertThat(d.get("status")).isEqualTo(status)));
    }
}
