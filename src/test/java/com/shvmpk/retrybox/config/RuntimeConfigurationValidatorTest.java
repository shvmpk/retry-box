package com.shvmpk.retrybox.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.support.TestProperties;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RuntimeConfigurationValidatorTest {

    @Test
    void acceptsRetryOverridesWithinGlobalLimits() {
        RetryBoxProperties properties =
                propertiesWithPolicy(JobType.REPORT_GENERATION, 3, Duration.ofSeconds(30), Duration.ofMinutes(10));

        assertThatCode(() -> new RuntimeConfigurationValidator(properties).validate())
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsTypePolicyWhoseInitialDelayExceedsItsMaximum() {
        RetryBoxProperties properties =
                propertiesWithPolicy(JobType.FILE_PROCESSING, 5, Duration.ofMinutes(10), Duration.ofMinutes(1));

        assertThatThrownBy(() -> new RuntimeConfigurationValidator(properties).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("file-processing.initial-delay");
    }

    @Test
    void rejectsTypePolicyBudgetAboveGlobalCeiling() {
        RetryBoxProperties properties =
                propertiesWithPolicy(JobType.EMAIL_NOTIFICATION, 21, Duration.ofSeconds(5), Duration.ofMinutes(30));

        assertThatThrownBy(() -> new RuntimeConfigurationValidator(properties).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("email-notification.default-max-attempts");
    }

    @Test
    void rejectsEmptyTenantAllowlist() {
        RetryBoxProperties defaults = TestProperties.defaults();
        RetryBoxProperties properties = new RetryBoxProperties(
                defaults.worker(),
                defaults.retry(),
                defaults.admission(),
                new RetryBoxProperties.Tenants(java.util.List.of()),
                defaults.recovery(),
                defaults.messaging(),
                defaults.demo());

        assertThatThrownBy(() -> new RuntimeConfigurationValidator(properties).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retrybox.tenants.allowed");
    }

    @Test
    void rejectsInvalidTenantIdInAllowlist() {
        RetryBoxProperties defaults = TestProperties.defaults();
        RetryBoxProperties properties = new RetryBoxProperties(
                defaults.worker(),
                defaults.retry(),
                defaults.admission(),
                new RetryBoxProperties.Tenants(java.util.List.of("good", "bad tenant")),
                defaults.recovery(),
                defaults.messaging(),
                defaults.demo());

        assertThatThrownBy(() -> new RuntimeConfigurationValidator(properties).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("invalid tenant id");
    }

    @Test
    void acceptsEnabledDemoModeForAnAllowedTenant() {
        RetryBoxProperties properties =
                TestProperties.withDemo(new RetryBoxProperties.Demo(true, "demo"));

        assertThatCode(() -> new RuntimeConfigurationValidator(properties).validate())
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsEnabledDemoModeForTenantOutsideAllowlist() {
        RetryBoxProperties properties =
                TestProperties.withDemo(new RetryBoxProperties.Demo(true, "ops"));

        assertThatThrownBy(() -> new RuntimeConfigurationValidator(properties).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retrybox.demo.tenant");
    }

    @Test
    void rejectsInvalidDemoTenantIdEvenWhenDisabled() {
        RetryBoxProperties properties =
                TestProperties.withDemo(new RetryBoxProperties.Demo(false, "bad tenant"));

        assertThatThrownBy(() -> new RuntimeConfigurationValidator(properties).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retrybox.demo.tenant");
    }

    private static RetryBoxProperties propertiesWithPolicy(
            JobType type, int maxAttempts, Duration initialDelay, Duration maxDelay) {
        RetryBoxProperties defaults = TestProperties.defaults();
        RetryBoxProperties.Retry base = defaults.retry();
        RetryBoxProperties.Retry retry = new RetryBoxProperties.Retry(
                base.defaultMaxAttempts(),
                base.maxAllowedAttempts(),
                base.initialDelay(),
                base.maxDelay(),
                base.multiplier(),
                base.jitter(),
                base.manualRetryBudget(),
                Map.of(
                        type.policyKey(),
                        new RetryBoxProperties.RetryPolicyOverride(
                                initialDelay, maxDelay, base.multiplier(), base.jitter(), maxAttempts)));
        return TestProperties.withRetry(retry);
    }
}
