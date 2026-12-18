package com.shvmpk.retrybox.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.support.TestProperties;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.mock.env.MockEnvironment;

class RuntimeConfigurationValidatorTest {

    @Test
    void acceptsRetryOverridesWithinGlobalLimits() {
        RetryBoxProperties properties =
                propertiesWithPolicy(JobType.REPORT_GENERATION, 3, Duration.ofSeconds(30), Duration.ofMinutes(10));

        assertThatCode(() -> validator(properties).validate()).doesNotThrowAnyException();
    }

    @Test
    void rejectsTypePolicyWhoseInitialDelayExceedsItsMaximum() {
        RetryBoxProperties properties =
                propertiesWithPolicy(JobType.FILE_PROCESSING, 5, Duration.ofMinutes(10), Duration.ofMinutes(1));

        assertThatThrownBy(() -> validator(properties).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("file-processing.initial-delay");
    }

    @Test
    void rejectsTypePolicyBudgetAboveGlobalCeiling() {
        RetryBoxProperties properties =
                propertiesWithPolicy(JobType.EMAIL_NOTIFICATION, 21, Duration.ofSeconds(5), Duration.ofMinutes(30));

        assertThatThrownBy(() -> validator(properties).validate())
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
                defaults.demo(),
                defaults.status(),
                defaults.retention());

        assertThatThrownBy(() -> validator(properties).validate())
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
                defaults.demo(),
                defaults.status(),
                defaults.retention());

        assertThatThrownBy(() -> validator(properties).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("invalid tenant id");
    }

    @Test
    void acceptsEnabledDemoModeForAnAllowedTenant() {
        RetryBoxProperties properties = TestProperties.withDemo(new RetryBoxProperties.Demo(true, "demo"));

        assertThatCode(() -> validator(properties).validate()).doesNotThrowAnyException();
    }

    @Test
    void rejectsEnabledDemoModeForTenantOutsideAllowlist() {
        RetryBoxProperties properties = TestProperties.withDemo(new RetryBoxProperties.Demo(true, "ops"));

        assertThatThrownBy(() -> validator(properties).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retrybox.demo.tenant");
    }

    @Test
    void rejectsInvalidDemoTenantIdEvenWhenDisabled() {
        RetryBoxProperties properties = TestProperties.withDemo(new RetryBoxProperties.Demo(false, "bad tenant"));

        assertThatThrownBy(() -> validator(properties).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retrybox.demo.tenant");
    }

    @Test
    void rejectsEnabledDemoModeWhenProdProfileIsActive() {
        RetryBoxProperties properties = TestProperties.withDemo(new RetryBoxProperties.Demo(true, "demo"));
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");

        assertThatThrownBy(() -> validator(properties, environment).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retrybox.demo.enabled");
    }

    @Test
    void acceptsZeroStatusCacheTtlToDisableCaching() {
        RetryBoxProperties properties = TestProperties.withStatus(new RetryBoxProperties.Status(Duration.ZERO));

        assertThatCode(() -> validator(properties).validate()).doesNotThrowAnyException();
    }

    @Test
    void rejectsNegativeStatusCacheTtl() {
        RetryBoxProperties properties =
                TestProperties.withStatus(new RetryBoxProperties.Status(Duration.ofSeconds(-1)));

        assertThatThrownBy(() -> validator(properties).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retrybox.status.cache-ttl");
    }

    @Test
    void rejectsRetentionWithNonPositiveAges() {
        RetryBoxProperties properties = TestProperties.withRetention(new RetryBoxProperties.Retention(
                true, Duration.ofHours(1), Duration.ZERO, Duration.ofDays(30), 1000, 10));

        assertThatThrownBy(() -> validator(properties).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retrybox.retention.outbox-published-age");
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

    private static RuntimeConfigurationValidator validator(RetryBoxProperties properties) {
        return validator(properties, new MockEnvironment());
    }

    private static RuntimeConfigurationValidator validator(RetryBoxProperties properties, Environment environment) {
        return new RuntimeConfigurationValidator(properties, environment);
    }
}
