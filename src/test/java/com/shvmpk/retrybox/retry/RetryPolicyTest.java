package com.shvmpk.retrybox.retry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.support.TestProperties;
import java.time.Duration;
import java.util.Map;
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

        assertThat(policy.delayForAttempt(JobType.EMAIL_NOTIFICATION, 1)).isEqualTo(Duration.ofSeconds(2));
        assertThat(policy.delayForAttempt(JobType.EMAIL_NOTIFICATION, 2)).isEqualTo(Duration.ofSeconds(4));
        assertThat(policy.delayForAttempt(JobType.EMAIL_NOTIFICATION, 3)).isEqualTo(Duration.ofSeconds(8));
    }

    @Test
    void capsDelayAtConfiguredMaximum() {
        RetryPolicy policy = new RetryPolicy(propertiesWithJitter(0.0), random);
        when(random.nextDouble()).thenReturn(0.5);

        assertThat(policy.delayForAttempt(JobType.REPORT_GENERATION, 10)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void appliesJitterWithinConfiguredBounds() {
        RetryPolicy policy = new RetryPolicy(propertiesWithJitter(0.2), random);
        when(random.nextDouble()).thenReturn(0.0, 1.0);

        assertThat(policy.delayForAttempt(JobType.FILE_PROCESSING, 1)).isEqualTo(Duration.ofMillis(1600));
        assertThat(policy.delayForAttempt(JobType.FILE_PROCESSING, 1)).isEqualTo(Duration.ofMillis(2400));
    }

    @Test
    void appliesTypeSpecificOverride() {
        RetryPolicy policy = new RetryPolicy(
                propertiesWithPolicies(Map.of(
                        JobType.REPORT_GENERATION.policyKey(),
                        new RetryBoxProperties.RetryPolicyOverride(
                                Duration.ofSeconds(30), Duration.ofMinutes(10), 3.0, 0.0, 2))),
                random);
        when(random.nextDouble()).thenReturn(0.5);

        assertThat(policy.delayForAttempt(JobType.REPORT_GENERATION, 1)).isEqualTo(Duration.ofSeconds(30));
        assertThat(policy.delayForAttempt(JobType.REPORT_GENERATION, 2)).isEqualTo(Duration.ofSeconds(90));
        assertThat(policy.delayForAttempt(JobType.REPORT_GENERATION, 3))
                .isEqualTo(Duration.ofMinutes(4).plusSeconds(30));
        assertThat(policy.delayForAttempt(JobType.REPORT_GENERATION, 4)).isEqualTo(Duration.ofMinutes(10));

        // A type without an override keeps the global policy.
        assertThat(policy.delayForAttempt(JobType.EMAIL_NOTIFICATION, 1)).isEqualTo(Duration.ofSeconds(2));
    }

    @Test
    void inheritsGlobalValuesForUnsetOverrideFields() {
        RetryPolicy policy = new RetryPolicy(
                propertiesWithPolicies(Map.of(
                        JobType.FILE_PROCESSING.policyKey(),
                        new RetryBoxProperties.RetryPolicyOverride(null, null, null, null, 9))),
                random);
        when(random.nextDouble()).thenReturn(0.5);

        assertThat(policy.delayForAttempt(JobType.FILE_PROCESSING, 2)).isEqualTo(Duration.ofSeconds(4));
    }

    @Test
    void rejectsUnknownPolicyKeysAtStartup() {
        RetryPolicy policy = new RetryPolicy(
                propertiesWithPolicies(Map.of(
                        "unknown-type", new RetryBoxProperties.RetryPolicyOverride(null, null, null, null, null))),
                random);

        assertThatThrownBy(policy::validatePolicyKeys)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retrybox.retry.policies.unknown-type");
    }

    @Test
    void rejectsAttemptNumbersBelowOne() {
        RetryPolicy policy = new RetryPolicy(propertiesWithJitter(0.2), random);

        assertThatThrownBy(() -> policy.delayForAttempt(JobType.EMAIL_NOTIFICATION, 0))
                .isInstanceOf(IllegalArgumentException.class);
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
                retry.manualRetryBudget(),
                retry.policies()));
    }

    private static RetryBoxProperties propertiesWithPolicies(
            Map<String, RetryBoxProperties.RetryPolicyOverride> policies) {
        RetryBoxProperties defaults = TestProperties.defaults();
        RetryBoxProperties.Retry retry = defaults.retry();
        return TestProperties.withRetry(new RetryBoxProperties.Retry(
                retry.defaultMaxAttempts(),
                retry.maxAllowedAttempts(),
                retry.initialDelay(),
                retry.maxDelay(),
                retry.multiplier(),
                retry.jitter(),
                retry.manualRetryBudget(),
                policies));
    }
}
