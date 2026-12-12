package com.shvmpk.retrybox.retry;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import java.time.Duration;
import java.util.random.RandomGenerator;
import org.springframework.stereotype.Component;

@Component
public class RetryPolicy {

    private final RetryBoxProperties.Retry config;
    private final RandomGenerator random;

    public RetryPolicy(RetryBoxProperties properties, RandomGenerator random) {
        this.config = properties.retry();
        this.random = random;
    }

    public Duration delayForAttempt(int attemptNumber) {
        if (attemptNumber < 1) {
            throw new IllegalArgumentException("Attempt number must be at least 1");
        }

        double exponential = config.initialDelay().toMillis() * Math.pow(config.multiplier(), attemptNumber - 1);
        double capped = Math.min(exponential, config.maxDelay().toMillis());
        double jitterRange = config.jitter();
        double factor = 1.0 - jitterRange + (2.0 * jitterRange * random.nextDouble());
        long delayMillis = Math.max(0L, Math.round(capped * factor));
        return Duration.ofMillis(delayMillis);
    }
}
