package com.shvmpk.retrybox.config;

import jakarta.annotation.PostConstruct;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Validates relationships between configuration values that bean validation cannot express on
 * individual fields. Invalid timing relationships fail startup rather than producing a runtime that
 * silently loses leases.
 */
@Component
public class RuntimeConfigurationValidator {

    private final RetryBoxProperties properties;

    public RuntimeConfigurationValidator(RetryBoxProperties properties) {
        this.properties = properties;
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
    }

    private static void requirePositive(Duration value, String property) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalStateException(property + " must be a positive duration");
        }
    }
}
