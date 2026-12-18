package com.shvmpk.retrybox.outbox;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OutboxRepository {

    void append(OutboxEvent event);

    /**
     * Claims a batch of publishable events by pushing their next attempt past the publisher lease.
     * The claim is committed before network I/O so a slow or unavailable broker cannot hold row
     * locks. A crashed publisher leaves rows eligible again after the lease expires.
     */
    List<OutboxEvent> claimPending(Instant now, Duration publisherLease, int batchSize);

    void markPublished(UUID eventId, Instant publishedAt);

    void markFailed(UUID eventId, Instant nextAttemptAt, String error);

    long countPending();

    Optional<Instant> oldestPendingCreatedAt();

    /**
     * Reads the unpublished count and oldest timestamp together so the status endpoint does not
     * scan the outbox twice per poll.
     */
    OutboxPendingSnapshot pendingSnapshot();
}
