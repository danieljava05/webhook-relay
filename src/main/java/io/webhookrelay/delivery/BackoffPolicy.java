package io.webhookrelay.delivery;

import java.time.Duration;
import java.util.function.DoubleSupplier;

/** Exponential backoff with "equal jitter": half the delay is fixed, half is random, so retries do not stampede. */
public record BackoffPolicy(Duration base, Duration max, int maxAttempts) {

    public boolean exhausted(int attemptsMade) {
        return attemptsMade >= maxAttempts;
    }

    /** Delay before the next attempt, given how many attempts have already been made (at least 1). */
    public Duration delayAfter(int attemptsMade, DoubleSupplier random) {
        int shift = Math.min(Math.max(attemptsMade - 1, 0), 30);
        long uncapped = base.toMillis() * (1L << shift);
        long capped = Math.min(max.toMillis(), uncapped);
        double half = capped / 2.0;
        return Duration.ofMillis((long) (half + random.getAsDouble() * half));
    }
}
