package io.webhookrelay;

import io.webhookrelay.delivery.BackoffPolicy;
import io.webhookrelay.endpoint.TargetValidator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class RelayConfig {

    @Bean
    BackoffPolicy backoffPolicy(RelayProperties props) {
        var d = props.delivery();
        return new BackoffPolicy(d.baseDelay(), d.maxDelay(), d.maxAttempts());
    }

    @Bean
    TargetValidator targetValidator(RelayProperties props) {
        return new TargetValidator(props.delivery().allowPrivateTargets());
    }
}
