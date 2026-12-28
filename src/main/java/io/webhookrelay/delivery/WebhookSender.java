package io.webhookrelay.delivery;

import io.webhookrelay.RelayProperties;
import io.webhookrelay.endpoint.InvalidTargetException;
import io.webhookrelay.endpoint.TargetValidator;
import io.webhookrelay.signing.Signer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import org.springframework.stereotype.Component;

@Component
public class WebhookSender {

    public record Outcome(boolean success, Integer statusCode, String error, long durationMs) {
    }

    private final HttpClient http;
    private final TargetValidator validator;
    private final java.time.Duration timeout;

    WebhookSender(RelayProperties props, TargetValidator validator) {
        this.validator = validator;
        this.timeout = props.delivery().timeout();
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER) // a redirect could point at an internal address
                .connectTimeout(timeout)
                .build();
    }

    public Outcome send(PendingDelivery delivery) {
        long start = System.nanoTime();
        try {
            validator.validate(delivery.url());
            String body = delivery.body();
            long timestamp = Instant.now().getEpochSecond();
            HttpRequest request = HttpRequest.newBuilder(URI.create(delivery.url()))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "webhook-relay/0.1")
                    .header("X-Webhook-Id", delivery.eventId().toString())
                    .header("X-Webhook-Timestamp", Long.toString(timestamp))
                    .header("X-Webhook-Attempt", Integer.toString(delivery.attempts() + 1))
                    .header("X-Webhook-Signature", Signer.sign(delivery.secret(), timestamp, body))
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            int code = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            boolean ok = code >= 200 && code < 300;
            return new Outcome(ok, code, ok ? null : "HTTP " + code, elapsed(start));
        } catch (InvalidTargetException e) {
            return new Outcome(false, null, e.getMessage(), elapsed(start));
        } catch (IOException e) {
            return new Outcome(false, null, describe(e), elapsed(start));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Outcome(false, null, "interrupted", elapsed(start));
        } catch (RuntimeException e) {
            return new Outcome(false, null, describe(e), elapsed(start));
        }
    }

    private static long elapsed(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static String describe(Exception e) {
        String text = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        return text.length() > 300 ? text.substring(0, 300) : text;
    }
}
