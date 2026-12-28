package io.webhookrelay;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("relay")
public record RelayProperties(
        @NotBlank String apiKey,
        @DefaultValue Delivery delivery,
        @DefaultValue Worker worker) {

    public record Delivery(
            @DefaultValue("8") @Min(1) int maxAttempts,
            @DefaultValue("10s") Duration baseDelay,
            @DefaultValue("1h") Duration maxDelay,
            @DefaultValue("10s") Duration timeout,
            @DefaultValue("20") @Min(1) int batchSize,
            @DefaultValue("60s") Duration lease,
            @DefaultValue("false") boolean allowPrivateTargets) {
    }

    public record Worker(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("1000") long pollMillis) {
    }
}
