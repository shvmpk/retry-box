package com.shvmpk.retrybox.job.application;

import com.shvmpk.retrybox.job.domain.JobStatus;
import java.time.Instant;
import java.util.Map;

/**
 * Tenant dashboard summary enriched with the effective deployment limits. The read model reflects a
 * point in time; the frontend polls and compares {@code generatedAt} to show freshness.
 */
public record DashboardSummary(
        String tenantId,
        Instant generatedAt,
        Map<JobStatus, Long> statusCounts,
        Instant oldestDuePendingAt,
        Window window,
        Limits limits) {

    public record Window(
            int hours,
            long submitted,
            long completed,
            long dead,
            long cancelled,
            long retriesScheduled,
            Double averageAttemptDurationMs) {}

    public record Limits(
            int maxAttempts,
            int maxPayloadBytes,
            int maxPageSize,
            int priorityMax,
            int supportedPayloadSchemaVersion) {}
}
