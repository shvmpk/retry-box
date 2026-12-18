package com.shvmpk.retrybox.persistence;

import com.shvmpk.retrybox.outbox.OutboxEvent;
import com.shvmpk.retrybox.outbox.OutboxPendingSnapshot;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcOutboxRepository implements OutboxRepository {

    private static final String OUTBOX_COLUMNS = """
            id, aggregate_type, aggregate_id, event_type, payload::text AS payload,
            available_at, created_at, published_at, attempts, next_attempt_at, last_error
            """;

    private static final String CLAIMED_OUTBOX_COLUMNS = """
            event.id AS id, event.aggregate_type, event.aggregate_id, event.event_type,
            event.payload::text AS payload, event.available_at, event.created_at, event.published_at,
            event.attempts, event.next_attempt_at, event.last_error
            """;

    private static final RowMapper<OutboxEvent> OUTBOX_MAPPER = JdbcOutboxRepository::mapEvent;

    private final JdbcClient jdbc;

    public JdbcOutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void append(OutboxEvent event) {
        jdbc.sql("""
                        INSERT INTO outbox_events (
                            id, aggregate_type, aggregate_id, event_type, payload, available_at,
                            created_at, published_at, attempts, next_attempt_at, last_error
                        ) VALUES (
                            :id, :aggregateType, :aggregateId, :eventType, CAST(:payload AS jsonb),
                            :availableAt, :createdAt, :publishedAt, :attempts, :nextAttemptAt, :lastError
                        )
                        """)
                .param("id", event.id())
                .param("aggregateType", event.aggregateType())
                .param("aggregateId", event.aggregateId())
                .param("eventType", event.eventType())
                .param("payload", event.payload())
                .param("availableAt", timestamp(event.availableAt()))
                .param("createdAt", timestamp(event.createdAt()))
                .param("publishedAt", timestamp(event.publishedAt()))
                .param("attempts", event.attempts())
                .param("nextAttemptAt", timestamp(event.nextAttemptAt()))
                .param("lastError", event.lastError())
                .update();
    }

    @Override
    @Transactional
    public List<OutboxEvent> claimPending(Instant now, Duration publisherLease, int batchSize) {
        return jdbc.sql("""
                        WITH candidate AS (
                            SELECT id
                            FROM outbox_events
                            WHERE published_at IS NULL
                              AND available_at <= :now
                              AND next_attempt_at <= :now
                            ORDER BY available_at ASC, created_at ASC
                            LIMIT :batchSize
                            FOR UPDATE SKIP LOCKED
                        )
                        UPDATE outbox_events event
                        SET attempts = event.attempts + 1,
                            next_attempt_at = :leaseUntil,
                            last_error = NULL
                        FROM candidate
                        WHERE event.id = candidate.id
                        RETURNING %s
                        """.formatted(CLAIMED_OUTBOX_COLUMNS))
                .param("now", timestamp(now))
                .param("leaseUntil", timestamp(now.plus(publisherLease)))
                .param("batchSize", batchSize)
                .query(OUTBOX_MAPPER)
                .list();
    }

    @Override
    @Transactional
    public void markPublished(UUID eventId, Instant publishedAt) {
        jdbc.sql("""
                        UPDATE outbox_events
                        SET published_at = :publishedAt,
                            next_attempt_at = :publishedAt,
                            last_error = NULL
                        WHERE id = :eventId
                          AND published_at IS NULL
                        """)
                .param("publishedAt", timestamp(publishedAt))
                .param("eventId", eventId)
                .update();
    }

    @Override
    @Transactional
    public void markFailed(UUID eventId, Instant nextAttemptAt, String error) {
        jdbc.sql("""
                        UPDATE outbox_events
                        SET next_attempt_at = :nextAttemptAt,
                            last_error = :error
                        WHERE id = :eventId
                          AND published_at IS NULL
                        """)
                .param("nextAttemptAt", timestamp(nextAttemptAt))
                .param("error", error)
                .param("eventId", eventId)
                .update();
    }

    @Override
    public long countPending() {
        return jdbc.sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL")
                .query(Long.class)
                .single();
    }

    @Override
    public Optional<Instant> oldestPendingCreatedAt() {
        List<Instant> values = jdbc.sql(
                        "SELECT min(created_at) AS created_at FROM outbox_events WHERE published_at IS NULL")
                .query((rs, rowNum) -> instant(rs, "created_at"))
                .list();
        if (values.isEmpty() || values.get(0) == null) {
            return Optional.empty();
        }
        return Optional.of(values.get(0));
    }

    @Override
    public OutboxPendingSnapshot pendingSnapshot() {
        return jdbc.sql("""
                        SELECT count(*) AS pending_count, min(created_at) AS oldest_created_at
                        FROM outbox_events
                        WHERE published_at IS NULL
                        """)
                .query((rs, rowNum) ->
                        new OutboxPendingSnapshot(rs.getLong("pending_count"), instant(rs, "oldest_created_at")))
                .single();
    }

    private static OutboxEvent mapEvent(ResultSet rs, int rowNum) throws SQLException {
        return new OutboxEvent(
                rs.getObject("id", UUID.class),
                rs.getString("aggregate_type"),
                rs.getObject("aggregate_id", UUID.class),
                rs.getString("event_type"),
                rs.getString("payload"),
                instant(rs, "available_at"),
                instant(rs, "created_at"),
                instant(rs, "published_at"),
                rs.getInt("attempts"),
                instant(rs, "next_attempt_at"),
                rs.getString("last_error"));
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
