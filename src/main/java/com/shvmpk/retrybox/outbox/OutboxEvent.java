package com.shvmpk.retrybox.outbox;

import java.time.Instant;
import java.util.UUID;

/**
 * A durable record of an event that must be published to the message broker. Outbox rows are
 * written in the same database transaction as the state change they describe, which removes the
 * dual-write failure mode between PostgreSQL and RabbitMQ.
 */
public record OutboxEvent(
        UUID id,
        String aggregateType,
        UUID aggregateId,
        String eventType,
        String payload,
        Instant availableAt,
        Instant createdAt,
        Instant publishedAt,
        int attempts,
        Instant nextAttemptAt,
        String lastError) {}
