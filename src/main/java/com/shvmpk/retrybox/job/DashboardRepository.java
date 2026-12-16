package com.shvmpk.retrybox.job;

import java.time.Instant;
import java.util.List;

/**
 * Read-only projection over the authoritative job store. All queries are tenant-scoped; no method
 * mutates job, attempt, event, or outbox state.
 */
public interface DashboardRepository {

    DashboardSnapshot snapshot(String tenantId, Instant since, Instant now);

    List<ActivityBucket> activity(String tenantId, Instant from, Instant to);
}
