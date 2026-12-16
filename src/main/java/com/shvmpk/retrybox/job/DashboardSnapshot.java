package com.shvmpk.retrybox.job;

import com.shvmpk.retrybox.job.domain.JobStatus;
import java.time.Instant;
import java.util.Map;

/**
 * Raw tenant-scoped dashboard read model. Current inventory and windowed lifecycle counts come from
 * different tables, so they are intentionally kept separate from the write-side job aggregates.
 */
public record DashboardSnapshot(
        Map<JobStatus, Long> statusCounts,
        Instant oldestDuePendingAt,
        long submittedSince,
        long completedSince,
        long deadSince,
        long cancelledSince,
        long retriesScheduledSince,
        Double averageAttemptDurationMs) {}
