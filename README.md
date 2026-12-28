# webhook-relay

Reliable outbound webhooks. Your system publishes an event once; webhook-relay delivers it to every
subscribed endpoint, signed, retried with backoff, dead-lettered when an endpoint stays down, and
replayable once it is fixed.

Java 25, Spring Boot 3.5, PostgreSQL. No message broker: PostgreSQL is the queue.

## Guarantees

- **Accepted means stored.** An event and its deliveries are written in one transaction, so an accepted event cannot be lost between "accepted" and "queued".
- **At-least-once delivery.** A delivery is retried until it gets a 2xx or runs out of attempts. A receiver can see the same event twice, for example if it answered but the response was lost, so it must deduplicate on the `X-Webhook-Id` header (the event id).
- **Identical bytes on every retry.** The body is built only from stored values, so retries are byte-for-byte the same and the signature check is stable.
- **No double sending between workers.** Workers claim rows with `FOR UPDATE SKIP LOCKED` and a lease. If a worker crashes, the lease expires and another worker picks the delivery up.
- **Idempotent publishing.** The same `Idempotency-Key` returns the original event. Reusing a key with a different body is a `409`.

## What it does not do (yet)

- Ordering. Deliveries to one endpoint are not guaranteed to arrive in publish order.
- Per-endpoint rate limits or circuit breaking. A slow endpoint only ties up a virtual thread.
- Secret rotation, and per-tenant keys. There is one API key for the whole service.
- Secrets are stored in the database as plain text because the service needs them to sign. Protect the database accordingly.

## Run it

```
docker compose up -d                # local PostgreSQL
export RELAY_API_KEY=choose-a-long-random-value
./mvnw spring-boot:run
```

The service refuses to start without `RELAY_API_KEY`. Send it as `X-Api-Key` on every `/api/` call.

## API

```
POST /api/v1/endpoints           {"url":"https://example.com/hooks","eventTypes":["payment.succeeded"]}
                                 -> 201 {id, url, eventTypes, secret}   (the secret is shown only here)
GET  /api/v1/endpoints

POST /api/v1/events              {"type":"payment.succeeded","data":{...}}   Idempotency-Key: <optional>
                                 -> 202 {eventId, deliveries, duplicate}
GET  /api/v1/events/{id}/deliveries
                                 -> [{id, endpointId, status, attempts, lastStatusCode, lastError}]
POST /api/v1/deliveries/{id}/replay   re-queues a DEAD or DELIVERED delivery
```

`eventTypes` can be `["*"]` to receive everything. Delivery status is `PENDING`, `DELIVERED` or `DEAD`.

## What the receiver gets

```
POST <your url>
Content-Type: application/json
X-Webhook-Id: <event id>            deduplicate on this
X-Webhook-Timestamp: 1735000000
X-Webhook-Attempt: 2
X-Webhook-Signature: t=1735000000,v1=<hex hmac-sha256>

{"id":"<event id>","type":"payment.succeeded","createdAt":"2026-12-28T10:00:00Z","data":{...}}
```

The signature is HMAC-SHA256 over `<timestamp>.<raw body>` with the endpoint secret. Verify it on the
raw bytes, compare in constant time, and reject timestamps older than a few minutes
(`io.webhookrelay.signing.Signer.verify` shows the exact steps).

Any non-2xx answer, timeout or connection error counts as a failed attempt. Redirects are not followed.

## Retries

Delay after attempt *n* is `min(max-delay, base-delay * 2^(n-1))` with equal jitter (half fixed, half
random). Defaults: 8 attempts, 10 s base, 1 h cap. After the last attempt the delivery becomes `DEAD`
and stays visible until you replay it.

## Security notes

- Endpoint URLs that point at loopback, private, link-local or carrier-grade-NAT addresses are refused, both when the endpoint is created and again right before each delivery. This is the main defence against SSRF. Set `relay.delivery.allow-private-targets=true` only for local development.
- Redirects are never followed.
- The API key is compared in constant time.

## Tests

```
./mvnw test
```

Unit tests cover signing, backoff and URL validation. Integration tests use Testcontainers (Docker
required) and cover signed delivery, retry with identical bodies, dead-lettering and replay, an
unreachable endpoint, idempotency, concurrent workers never claiming the same delivery, lease expiry, and
the API key.
