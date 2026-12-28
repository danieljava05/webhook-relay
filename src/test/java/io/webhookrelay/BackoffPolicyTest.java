package io.webhookrelay;

import static org.assertj.core.api.Assertions.assertThat;

import io.webhookrelay.delivery.BackoffPolicy;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class BackoffPolicyTest {

    private final BackoffPolicy policy = new BackoffPolicy(Duration.ofSeconds(10), Duration.ofHours(1), 5);

    @Test
    void delaysDoubleEachAttemptWhenJitterIsAtItsMaximum() {
        assertThat(policy.delayAfter(1, () -> 1.0)).isEqualTo(Duration.ofSeconds(10));
        assertThat(policy.delayAfter(2, () -> 1.0)).isEqualTo(Duration.ofSeconds(20));
        assertThat(policy.delayAfter(3, () -> 1.0)).isEqualTo(Duration.ofSeconds(40));
    }

    @Test
    void jitterNeverGoesBelowHalfTheDelay() {
        assertThat(policy.delayAfter(3, () -> 0.0)).isEqualTo(Duration.ofSeconds(20));
    }

    @Test
    void theDelayIsCappedAtTheMaximum() {
        assertThat(policy.delayAfter(20, () -> 1.0)).isEqualTo(Duration.ofHours(1));
        assertThat(policy.delayAfter(500, () -> 1.0)).isEqualTo(Duration.ofHours(1));
    }

    @Test
    void deliveriesAreExhaustedAtTheMaximumAttempts() {
        assertThat(policy.exhausted(4)).isFalse();
        assertThat(policy.exhausted(5)).isTrue();
        assertThat(policy.exhausted(6)).isTrue();
    }
}
