package com.shvmpk.retrybox.retry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.support.TestProperties;
import java.time.Duration;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RetryPolicyTest {

    @Mock
    private RandomGenerator random;

    @Test
    void doublesDelayPerAttemptWithoutJitter() {
        RetryPolicy policy = new RetryPolicy(propertiesWithJitter(0.0), random);
        when(random.nextDouble()).thenReturn(0.5);

        assertThat(policy.delayForAttempt(1)).isEqualTo(Duration.ofSeconds(2));
        assertThat(policy.delayForAttempt(2)).isEqualTo(Duration.ofSeconds(4));
        assertThat(policy.delayForAttempt(3)).isEqualTo(Duration.ofSeconds(8));
    }

    @Test
    void capsDelayAtConfiguredMaximum() {
        RetryPolicy policy = new RetryPolicy(propertiesWithJitter(0.0), random);
        when(random.nextDouble()).thenReturn(0.5);

        assertThat(policy.delayForAttempt(10)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void appliesJitterWithinConfiguredBounds() {
        RetryPolicy policy = new RetryPolicy(propertiesWithJitter(0.2), random);
        when(random.nextDouble()).thenReturn(0.0, 1.0);

        assertThat(policy.delayForAttempt(1)).isEqualTo(Duration.ofMillis(1600));
        assertThat(policy.delayForAttempt(1)).isEqualTo(Duration.ofMillis(2400));
    }

    @Test
    void rejectsAttemptNumbersBelowOne() {
        RetryPolicy policy = new RetryPolicy(propertiesWithJitter(0.2), random);

        assertThatThrownBy(() -> policy.delayForAttempt(0)).isInstanceOf(IllegalArgumentException.class);
    }

    private static RetryBoxProperties propertiesWithJitter(double jitter) {
        RetryBoxProperties defaults = TestProperties.defaults();
        RetryBoxProperties.Retry retry = defaults.retry();
        return TestProperties.withRetry(new RetryBoxProperties.Retry(
                retry.defaultMaxAttempts(),
                retry.maxAllowedAttempts(),
                retry.initialDelay(),
                retry.maxDelay(),
                retry.multiplier(),
                jitter,
                retry.manualRetryBudget()));
    }
}
