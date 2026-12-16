package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.job.application.DashboardSummary;
import com.shvmpk.retrybox.job.domain.JobStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

public record DashboardSummaryResponse(
        Instant generatedAt,
        String tenantId,
        Map<JobStatus, Long> statusCounts,
        Long oldestDuePendingAgeSeconds,
        WindowResponse window,
        LimitsResponse limits) {

    public static DashboardSummaryResponse from(DashboardSummary summary) {
        Long oldestDuePendingAgeSeconds = summary.oldestDuePendingAt() == null
                ? null
                : Math.max(
                        0,
                        Duration.between(summary.oldestDuePendingAt(), summary.generatedAt())
                                .toSeconds());

        return new DashboardSummaryResponse(
                summary.generatedAt(),
                summary.tenantId(),
                summary.statusCounts(),
                oldestDuePendingAgeSeconds,
                new WindowResponse(
                        summary.window().hours(),
                        summary.window().submitted(),
                        summary.window().completed(),
                        summary.window().dead(),
                        summary.window().cancelled(),
                        summary.window().retriesScheduled(),
                        summary.window().averageAttemptDurationMs()),
                new LimitsResponse(
                        summary.limits().maxAttempts(),
                        summary.limits().maxPayloadBytes(),
                        summary.limits().maxPageSize(),
                        summary.limits().priorityMax(),
                        summary.limits().supportedPayloadSchemaVersion()));
    }

    public record WindowResponse(
            int hours,
            long submitted,
            long completed,
            long dead,
            long cancelled,
            long retriesScheduled,
            Double averageAttemptDurationMs) {}

    public record LimitsResponse(
            int maxAttempts,
            int maxPayloadBytes,
            int maxPageSize,
            int priorityMax,
            int supportedPayloadSchemaVersion) {}
}
