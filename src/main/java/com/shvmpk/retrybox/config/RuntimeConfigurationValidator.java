package com.shvmpk.retrybox.config;

import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Validates relationships between configuration values that bean validation cannot express on
 * individual fields. Invalid timing relationships fail startup rather than producing a runtime that
 * silently loses leases.
 */
@Component
public class RuntimeConfigurationValidator {

    private static final Pattern TENANT_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final RetryBoxProperties properties;
    private final Environment environment;

    public RuntimeConfigurationValidator(RetryBoxProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @PostConstruct
    void validate() {
        RetryBoxProperties.Worker worker = properties.worker();
        requirePositive(worker.pollInterval(), "retrybox.worker.poll-interval");
        requirePositive(worker.leaseDuration(), "retrybox.worker.lease-duration");
        requirePositive(worker.heartbeatInterval(), "retrybox.worker.heartbeat-interval");
        requirePositive(worker.maxExecutionTime(), "retrybox.worker.max-execution-time");
        requirePositive(worker.shutdownGrace(), "retrybox.worker.shutdown-grace");

        if (worker.heartbeatInterval().compareTo(worker.leaseDuration()) >= 0) {
            throw new IllegalStateException(
                    "retrybox.worker.heartbeat-interval must be shorter than retrybox.worker.lease-duration");
        }
        if (worker.pollInterval().compareTo(worker.leaseDuration()) >= 0) {
            throw new IllegalStateException(
                    "retrybox.worker.poll-interval must be shorter than retrybox.worker.lease-duration");
        }

        RetryBoxProperties.Tenants tenants = properties.tenants();
        if (tenants == null || tenants.allowed() == null || tenants.allowed().isEmpty()) {
            throw new IllegalStateException("retrybox.tenants.allowed must contain at least one tenant id");
        }
        for (String tenant : tenants.allowed()) {
            if (tenant == null || !TENANT_ID.matcher(tenant).matches()) {
                throw new IllegalStateException("retrybox.tenants.allowed contains an invalid tenant id: " + tenant);
            }
        }

        RetryBoxProperties.Demo demo = properties.demo();
        if (demo == null) {
            throw new IllegalStateException("retrybox.demo must be configured");
        }
        if (demo.tenant() == null || !TENANT_ID.matcher(demo.tenant()).matches()) {
            throw new IllegalStateException("retrybox.demo.tenant must be a valid tenant id");
        }
        if (demo.enabled() && !tenants.allowed().contains(demo.tenant())) {
            throw new IllegalStateException(
                    "retrybox.demo.tenant must be included in retrybox.tenants.allowed when retrybox.demo.enabled is true");
        }
        if (demo.enabled() && environment.acceptsProfiles(Profiles.of("prod"))) {
            throw new IllegalStateException("retrybox.demo.enabled must be false when the prod profile is active");
        }

        RetryBoxProperties.Retry retry = properties.retry();
        requirePositive(retry.initialDelay(), "retrybox.retry.initial-delay");
        requirePositive(retry.maxDelay(), "retrybox.retry.max-delay");
        if (retry.initialDelay().compareTo(retry.maxDelay()) > 0) {
            throw new IllegalStateException("retrybox.retry.initial-delay must not exceed retrybox.retry.max-delay");
        }
        if (retry.defaultMaxAttempts() > retry.maxAllowedAttempts()) {
            throw new IllegalStateException(
                    "retrybox.retry.default-max-attempts must not exceed retrybox.retry.max-allowed-attempts");
        }
        if (retry.policies() != null) {
            retry.policies().forEach((type, override) -> validateRetryOverride(type, override, retry));
        }

        RetryBoxProperties.Recovery recovery = properties.recovery();
        requirePositive(recovery.sweepInterval(), "retrybox.recovery.sweep-interval");
        requirePositive(recovery.retrySweepInterval(), "retrybox.recovery.retry-sweep-interval");

        RetryBoxProperties.Messaging messaging = properties.messaging();
        requirePositive(messaging.outboxPollInterval(), "retrybox.messaging.outbox-poll-interval");
        requirePositive(messaging.publisherLease(), "retrybox.messaging.publisher-lease");
        requirePositive(messaging.publishConfirmTimeout(), "retrybox.messaging.publish-confirm-timeout");
        requirePositive(messaging.publishInitialBackoff(), "retrybox.messaging.publish-initial-backoff");
        requirePositive(messaging.publishMaxBackoff(), "retrybox.messaging.publish-max-backoff");
        requirePositive(messaging.consumerRetryDelay(), "retrybox.messaging.consumer-retry-delay");
        if (messaging.publishInitialBackoff().compareTo(messaging.publishMaxBackoff()) > 0) {
            throw new IllegalStateException(
                    "retrybox.messaging.publish-initial-backoff must not exceed retrybox.messaging.publish-max-backoff");
        }
        if (messaging.publisherLease().compareTo(messaging.publishConfirmTimeout()) <= 0) {
            throw new IllegalStateException(
                    "retrybox.messaging.publisher-lease must be longer than retrybox.messaging.publish-confirm-timeout");
        }

        RetryBoxProperties.Status status = properties.status();
        if (status == null || status.cacheTtl() == null || status.cacheTtl().isNegative()) {
            throw new IllegalStateException("retrybox.status.cache-ttl must be zero or a positive duration");
        }

        RetryBoxProperties.Retention retention = properties.retention();
        if (retention == null) {
            throw new IllegalStateException("retrybox.retention must be configured");
        }
        requirePositive(retention.sweepInterval(), "retrybox.retention.sweep-interval");
        requirePositive(retention.outboxPublishedAge(), "retrybox.retention.outbox-published-age");
        requirePositive(retention.terminalEventAge(), "retrybox.retention.terminal-event-age");
        if (retention.batchSize() < 1) {
            throw new IllegalStateException("retrybox.retention.batch-size must be at least 1");
        }
        if (retention.maxBatchesPerRun() < 1) {
            throw new IllegalStateException("retrybox.retention.max-batches-per-run must be at least 1");
        }
    }

    private static void validateRetryOverride(
            String policyKey, RetryBoxProperties.RetryPolicyOverride override, RetryBoxProperties.Retry global) {
        String prefix = "retrybox.retry.policies." + policyKey;
        if (override == null) {
            throw new IllegalStateException(prefix + " must not be null");
        }
        if (override.initialDelay() != null) {
            requirePositive(override.initialDelay(), prefix + ".initial-delay");
        }
        if (override.maxDelay() != null) {
            requirePositive(override.maxDelay(), prefix + ".max-delay");
        }
        if (override.multiplier() != null && override.multiplier() < 1.0) {
            throw new IllegalStateException(prefix + ".multiplier must be at least 1.0");
        }
        if (override.jitter() != null && (override.jitter() < 0.0 || override.jitter() > 1.0)) {
            throw new IllegalStateException(prefix + ".jitter must be between 0.0 and 1.0");
        }
        if (override.defaultMaxAttempts() != null
                && (override.defaultMaxAttempts() < 1 || override.defaultMaxAttempts() > global.maxAllowedAttempts())) {
            throw new IllegalStateException(
                    prefix + ".default-max-attempts must be between 1 and " + global.maxAllowedAttempts());
        }
        RetryBoxProperties.RetryPolicyOverride effective = global.policyFor(policyKey);
        if (effective.initialDelay().compareTo(effective.maxDelay()) > 0) {
            throw new IllegalStateException(prefix + ".initial-delay must not exceed " + prefix + ".max-delay");
        }
    }

    private static void requirePositive(Duration value, String property) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalStateException(property + " must be a positive duration");
        }
    }
}
