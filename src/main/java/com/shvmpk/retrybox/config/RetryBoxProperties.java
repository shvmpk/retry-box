package com.shvmpk.retrybox.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "retrybox")
public record RetryBoxProperties(
        @Valid @NotNull Worker worker,
        @Valid @NotNull Retry retry,
        @Valid @NotNull Admission admission,
        @Valid @NotNull Recovery recovery,
        @Valid @NotNull Messaging messaging) {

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
            @Min(0) int manualRetryBudget) {}

    public record Admission(
            @Min(1) int maxPayloadBytes,
            @Min(1) int maxPendingPerTenant,
            @Min(1) int maxPageSize) {}

    public record Recovery(
            @NotNull Duration sweepInterval,
            @NotNull Duration retrySweepInterval,
            @Min(1) int batchSize) {}

    public record Messaging(
            boolean enabled,
            @NotNull Duration outboxPollInterval,
            @Min(1) int publisherBatchSize,
            @NotNull Duration publisherLease,
            @NotNull Duration publishConfirmTimeout,
            @NotNull Duration publishInitialBackoff,
            @NotNull Duration publishMaxBackoff,
            @Min(1) int consumerPrefetch,
            @NotNull Duration consumerRetryDelay,
            @Min(1) int consumerMaxRetries) {}
}
