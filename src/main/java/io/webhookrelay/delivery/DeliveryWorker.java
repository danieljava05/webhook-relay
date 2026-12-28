package io.webhookrelay.delivery;

import io.webhookrelay.RelayProperties;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Polls for due deliveries and sends them in parallel on virtual threads. Safe to run in several instances. */
@Component
@ConditionalOnProperty(name = "relay.worker.enabled", havingValue = "true", matchIfMissing = true)
class DeliveryWorker {

    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

    private final DeliveryRepository repository;
    private final WebhookSender sender;
    private final BackoffPolicy backoff;
    private final RelayProperties props;

    DeliveryWorker(DeliveryRepository repository, WebhookSender sender, BackoffPolicy backoff, RelayProperties props) {
        this.repository = repository;
        this.sender = sender;
        this.backoff = backoff;
        this.props = props;
    }

    @Scheduled(fixedDelayString = "${relay.worker.poll-millis:1000}")
    void poll() {
        try {
            List<UUID> ids = repository.claimDue(props.delivery().batchSize(), props.delivery().lease());
            if (ids.isEmpty()) {
                return;
            }
            List<PendingDelivery> batch = repository.load(ids);
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                for (PendingDelivery delivery : batch) {
                    executor.submit(() -> process(delivery));
                }
            }
        } catch (RuntimeException e) {
            log.error("Delivery poll failed", e);
        }
    }

    private void process(PendingDelivery delivery) {
        try {
            var outcome = sender.send(delivery);
            int attemptsAfter = delivery.attempts() + 1;
            if (outcome.success()) {
                repository.recordSuccess(delivery.id(), attemptsAfter, outcome.statusCode(), outcome.durationMs());
                return;
            }
            boolean dead = backoff.exhausted(attemptsAfter);
            Duration delay = dead ? Duration.ZERO
                    : backoff.delayAfter(attemptsAfter, ThreadLocalRandom.current()::nextDouble);
            repository.recordFailure(delivery.id(), attemptsAfter, outcome.statusCode(), outcome.error(),
                    outcome.durationMs(), dead, delay);
        } catch (RuntimeException e) {
            // The lease expires and the delivery is claimed again, so nothing is lost.
            log.error("Could not record the result of delivery {}", delivery.id(), e);
        }
    }
}
