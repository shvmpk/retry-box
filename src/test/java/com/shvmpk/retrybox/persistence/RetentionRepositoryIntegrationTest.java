package com.shvmpk.retrybox.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.maintenance.RetentionRepository;
import com.shvmpk.retrybox.outbox.OutboxEvent;
import com.shvmpk.retrybox.outbox.OutboxEvents;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import com.shvmpk.retrybox.platform.JsonCodec;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(properties = {"retrybox.worker.enabled=false", "retrybox.messaging.enabled=false"})
class RetentionRepositoryIntegrationTest extends PostgresTestSupport {

    private static final Instant CUTOFF = Instant.parse("2026-10-01T00:00:00Z");

    @Autowired
    private RetentionRepository retentionRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private JsonCodec jsonCodec;

    @Autowired
    private JdbcClient jdbcClient;

    @Test
    void deletesOnlyPublishedOutboxRowsOlderThanCutoffInBatches() {
        OutboxEvent older = outboxEvent(CUTOFF.minus(Duration.ofDays(2)), CUTOFF.minus(Duration.ofDays(2)), "older");
        OutboxEvent newer = outboxEvent(CUTOFF.minus(Duration.ofDays(1)), CUTOFF.minus(Duration.ofDays(1)), "newer");
        OutboxEvent recent = outboxEvent(CUTOFF.minus(Duration.ofDays(3)), CUTOFF.plusSeconds(60), "recent");
        OutboxEvent unpublished =
                outboxEvent(CUTOFF.minus(Duration.ofDays(3)), CUTOFF.minus(Duration.ofDays(3)), "pending");
        outboxRepository.append(older);
        outboxRepository.append(newer);
        outboxRepository.append(recent);
        outboxRepository.append(unpublished);
        outboxRepository.markPublished(older.id(), CUTOFF.minus(Duration.ofDays(2)));
        outboxRepository.markPublished(newer.id(), CUTOFF.minus(Duration.ofDays(1)));
        outboxRepository.markPublished(recent.id(), CUTOFF.plusSeconds(60));

        assertThat(retentionRepository.deletePublishedOutboxBefore(CUTOFF, 1)).isEqualTo(1);
        assertThat(retentionRepository.deletePublishedOutboxBefore(CUTOFF, 1)).isEqualTo(1);
        assertThat(retentionRepository.deletePublishedOutboxBefore(CUTOFF, 1)).isZero();

        assertThat(outboxIds()).containsExactlyInAnyOrder(recent.id(), unpublished.id());
    }

    @Test
    void deletesOnlyOldEventsOfTerminalJobsInBatches() {
        UUID completedOld = insertJob(JobStatus.COMPLETED, CUTOFF.minus(Duration.ofDays(40)));
        UUID deadOld = insertJob(JobStatus.DEAD, CUTOFF.minus(Duration.ofDays(40)));
        UUID cancelledOld = insertJob(JobStatus.CANCELLED, CUTOFF.minus(Duration.ofDays(40)));
        UUID completedRecent = insertJob(JobStatus.COMPLETED, CUTOFF.plusSeconds(60));
        UUID pendingOld = insertJob(JobStatus.PENDING, null);

        Long completedOldFirst = insertEvent(completedOld, CUTOFF.minus(Duration.ofDays(41)), "SUBMITTED");
        Long completedOldSecond = insertEvent(completedOld, CUTOFF.minus(Duration.ofDays(40)), "COMPLETED");
        Long completedOldRecent = insertEvent(completedOld, CUTOFF.plusSeconds(60), "MANUAL_RETRY");
        Long deadOldEvent = insertEvent(deadOld, CUTOFF.minus(Duration.ofDays(40)), "DEAD");
        Long cancelledOldEvent = insertEvent(cancelledOld, CUTOFF.minus(Duration.ofDays(40)), "CANCELLED");
        Long completedRecentEvent = insertEvent(completedRecent, CUTOFF.minus(Duration.ofDays(30)), "COMPLETED");
        Long pendingOldEvent = insertEvent(pendingOld, CUTOFF.minus(Duration.ofDays(90)), "SUBMITTED");

        assertThat(retentionRepository.deleteTerminalJobEventsBefore(CUTOFF, 2)).isEqualTo(2);
        assertThat(retentionRepository.deleteTerminalJobEventsBefore(CUTOFF, 2)).isEqualTo(2);
        assertThat(retentionRepository.deleteTerminalJobEventsBefore(CUTOFF, 2)).isZero();

        assertThat(eventIds()).containsExactlyInAnyOrder(completedOldRecent, completedRecentEvent, pendingOldEvent);
        assertThat(eventIds()).doesNotContain(completedOldFirst, completedOldSecond, deadOldEvent, cancelledOldEvent);
    }

    private OutboxEvent outboxEvent(Instant availableAt, Instant createdAt, String reason) {
        return OutboxEvents.jobReady(
                UUID.randomUUID(),
                JobType.EMAIL_NOTIFICATION.name(),
                JobFixtures.TENANT,
                availableAt,
                createdAt,
                reason,
                jsonCodec);
    }

    private UUID insertJob(JobStatus status, Instant completedAt) {
        UUID id = UUID.randomUUID();
        Instant createdAt = CUTOFF.minus(Duration.ofDays(45));
        jdbcClient
                .sql("""
                        INSERT INTO jobs (
                            id, tenant_id, job_type, payload, payload_schema_version, payload_hash,
                            status, priority, attempt_count, max_attempts, next_execution_at,
                            created_at, updated_at, started_at, completed_at, claim_generation, version
                        ) VALUES (
                            :id, :tenantId, 'EMAIL_NOTIFICATION', CAST(:payload AS jsonb), 1, :payloadHash,
                            :status, 100, 0, 5, :nextExecutionAt, :createdAt, :createdAt,
                            :startedAt, :completedAt, 0, 0
                        )
                        """)
                .param("id", id)
                .param("tenantId", JobFixtures.TENANT)
                .param("payload", "{\"recipient\":\"user@example.com\",\"subject\":\"Retention\"}")
                .param("payloadHash", "hash-" + id)
                .param("status", status.name())
                .param("nextExecutionAt", timestamp(createdAt))
                .param("createdAt", timestamp(createdAt))
                .param("startedAt", status == JobStatus.PENDING ? null : timestamp(createdAt))
                .param("completedAt", completedAt == null ? null : timestamp(completedAt))
                .update();
        return id;
    }

    private Long insertEvent(UUID jobId, Instant occurredAt, String eventType) {
        return jdbcClient
                .sql("""
                        INSERT INTO job_events (job_id, event_type, occurred_at)
                        VALUES (:jobId, :eventType, :occurredAt)
                        RETURNING id
                        """)
                .param("jobId", jobId)
                .param("eventType", eventType)
                .param("occurredAt", timestamp(occurredAt))
                .query(Long.class)
                .single();
    }

    private List<UUID> outboxIds() {
        return jdbcClient.sql("SELECT id FROM outbox_events").query(UUID.class).list();
    }

    private List<Long> eventIds() {
        return jdbcClient.sql("SELECT id FROM job_events").query(Long.class).list();
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
