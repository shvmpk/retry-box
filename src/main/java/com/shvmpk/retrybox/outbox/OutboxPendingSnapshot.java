package com.shvmpk.retrybox.outbox;

import java.time.Instant;

/**
 * Pending outbox summary read in one database round trip. The oldest timestamp is {@code null}
 * when there are no unpublished rows.
 */
public record OutboxPendingSnapshot(long pendingCount, Instant oldestPendingCreatedAt) {}
