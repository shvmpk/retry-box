package com.shvmpk.retrybox.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "retrybox")
public record RetryBoxProperties(
        @Valid @NotNull Worker worker,
        @Valid @NotNull Retry retry,
        @Valid @NotNull Admission admission,
        @Valid @NotNull Tenants tenants,
        @Valid @NotNull Recovery recovery,
        @Valid @NotNull Messaging messaging,
        @Valid @NotNull Demo demo,
        @Valid @NotNull Status status,
        @Valid @NotNull Retention retention) {

    public record Worker(
            boolean enabled,
            @Min(1) int concurrency,
            @Min(0) int queueCapacity,
            @NotNull Duration pollInterval,
            @NotNull Duration leaseDuration,
            @NotNull Duration heartbeatInterval,
            @NotNull Duration maxExecutionTime,
            @NotNull Duration shutdownGrace) {}

    public record Retry(
            @Min(1) int defaultMaxAttempts,
            @Min(1) int maxAllowedAttempts,
            @NotNull Duration initialDelay,
            @NotNull Duration maxDelay,
            @DecimalMin("1.0") double multiplier,
            @DecimalMin("0.0") @DecimalMax("1.0") double jitter,
            @Min(0) int manualRetryBudget,
            Map<String, @Valid RetryPolicyOverride> policies) {

        /**
         * Resolves the effective policy for a job type key (for example
         * {@code email-notification}). Global retry settings form the baseline; entries in
         * {@code retrybox.retry.policies} override only the fields they set.
         */
        public RetryPolicyOverride policyFor(String policyKey) {
            RetryPolicyOverride override = policies == null ? null : policies.get(policyKey);
            if (override == null) {
                return new RetryPolicyOverride(initialDelay, maxDelay, multiplier, jitter, defaultMaxAttempts);
            }
            return new RetryPolicyOverride(
                    override.initialDelay() == null ? initialDelay : override.initialDelay(),
                    override.maxDelay() == null ? maxDelay : override.maxDelay(),
                    override.multiplier() == null ? multiplier : override.multiplier(),
                    override.jitter() == null ? jitter : override.jitter(),
                    override.defaultMaxAttempts() == null ? defaultMaxAttempts : override.defaultMaxAttempts());
        }
    }

    /**
     * Partial override of the global retry policy for one job type. Null fields inherit the global
     * value, so an operator can change one dimension without restating the rest.
     */
    public record RetryPolicyOverride(
            Duration initialDelay, Duration maxDelay, Double multiplier, Double jitter, Integer defaultMaxAttempts) {}

    public record Admission(
            @Min(1) int maxPayloadBytes,
            @Min(1) int maxPendingPerTenant,
            @Min(1) int maxPageSize) {}

    /**
     * Tenants addressable through this deployment. Order is significant: the first configured
     * tenant is the dashboard default.
     */
    public record Tenants(List<String> allowed) {
        public Tenants {
            allowed = allowed == null
                    ? List.of()
                    : allowed.stream()
                            .filter(Objects::nonNull)
                            .map(String::trim)
                            .filter(value -> !value.isEmpty())
                            .distinct()
                            .toList();
        }

        public String defaultTenant() {
            return allowed.isEmpty() ? null : allowed.getFirst();
        }
    }

    public record Recovery(
            @NotNull Duration sweepInterval,
            @NotNull Duration retrySweepInterval,
            @Min(1) int batchSize) {}

    /**
     * Opt-in demonstration mode. Disabled by default and in production; local compose turns it on
     * for the configured demo tenant.
     */
    public record Demo(boolean enabled, String tenant) {
        public Demo {
            tenant = tenant == null ? null : tenant.trim();
        }
    }

    public record Messaging(
            boolean enabled,
            @NotNull Duration outboxPollInterval,
            @Min(1) int publisherBatchSize,
            @NotNull Duration publisherLease,
            @NotNull Duration publishConfirmTimeout,
            @NotNull Duration publishInitialBackoff,
            @NotNull Duration publishMaxBackoff,
            @NotNull Duration consumerRetryDelay,
            @Min(1) int consumerMaxRetries) {}

    /**
     * Operator-facing status snapshot settings. A short cache keeps multiple dashboard tabs from
     * repeating the same database and broker probes on every poll; zero disables caching.
     */
    public record Status(@NotNull Duration cacheTtl) {}

    /**
     * Bounded background cleanup for append-only history. Unpublished outbox rows are never
     * deleted, and job events are pruned only for terminal jobs older than the configured age.
     */
    public record Retention(
            boolean enabled,
            @NotNull Duration sweepInterval,
            @NotNull Duration outboxPublishedAge,
            @NotNull Duration terminalEventAge,
            @Min(1) int batchSize,
            @Min(1) int maxBatchesPerRun) {}
}
