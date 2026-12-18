package com.shvmpk.retrybox.maintenance;

import java.time.Instant;

public interface RetentionRepository {

    /**
     * Deletes at most {@code batchSize} published outbox rows older than {@code cutoff}.
     * Unpublished rows are never deleted because they are durable delivery intents.
     */
    int deletePublishedOutboxBefore(Instant cutoff, int batchSize);

    /**
     * Deletes at most {@code batchSize} events for terminal jobs that completed before
     * {@code cutoff}. Events for active jobs and recent terminal jobs are retained.
     */
    int deleteTerminalJobEventsBefore(Instant cutoff, int batchSize);
}
