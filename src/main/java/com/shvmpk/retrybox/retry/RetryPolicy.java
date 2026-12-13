package com.shvmpk.retrybox.retry;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.job.domain.JobType;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.random.RandomGenerator;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class RetryPolicy {

    private final RetryBoxProperties.Retry config;
    private final RandomGenerator random;

    public RetryPolicy(RetryBoxProperties properties, RandomGenerator random) {
        this.config = properties.retry();
        this.random = random;
    }

    @PostConstruct
    void validatePolicyKeys() {
        Set<String> knownKeys =
                Arrays.stream(JobType.values()).map(JobType::policyKey).collect(Collectors.toUnmodifiableSet());
        if (config.policies() == null) {
            return;
        }
        config.policies().keySet().forEach(key -> {
            if (!knownKeys.contains(key)) {
                throw new IllegalStateException(
                        "retrybox.retry.policies." + key + " does not match a supported job type");
            }
        });
    }

    /**
     * Calculates the backoff for the next attempt of a job type. Type-specific overrides are merged
     * over the global retry settings before the exponential formula is applied.
     */
    public Duration delayForAttempt(JobType type, int attemptNumber) {
        if (attemptNumber < 1) {
            throw new IllegalArgumentException("Attempt number must be at least 1");
        }

        RetryBoxProperties.RetryPolicyOverride policy = config.policyFor(type.policyKey());
        double exponential = policy.initialDelay().toMillis() * Math.pow(policy.multiplier(), attemptNumber - 1);
        double capped = Math.min(exponential, policy.maxDelay().toMillis());
        double jitterRange = policy.jitter();
        double factor = 1.0 - jitterRange + (2.0 * jitterRange * random.nextDouble());
        long delayMillis = Math.max(0L, Math.round(capped * factor));
        return Duration.ofMillis(delayMillis);
    }
}
