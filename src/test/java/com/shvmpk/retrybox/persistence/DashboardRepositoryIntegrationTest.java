package com.shvmpk.retrybox.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shvmpk.retrybox.job.ActivityBucket;
import com.shvmpk.retrybox.job.DashboardRepository;
import com.shvmpk.retrybox.job.DashboardSnapshot;
import com.shvmpk.retrybox.job.domain.JobEventType;
import com.shvmpk.retrybox.job.domain.JobStatus;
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
class DashboardRepositoryIntegrationTest extends PostgresTestSupport {

    private static final String TENANT = "tenant-a";
    private static final String OTHER_TENANT = "tenant-b";
    private static final Instant NOW = Instant.parse("2026-05-01T10:30:00Z");
    private static final Instant SINCE = NOW.minus(Duration.ofHours(24));

    @Autowired
    private DashboardRepository dashboardRepository;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void aggregatesTenantInventoryWindowAndAttemptDurationWithoutLeakingOtherTenants() {
        UUID pending = insertJob(TENANT, JobStatus.PENDING, NOW.minusSeconds(120), NOW.minus(Duration.ofHours(2)));
        UUID retry = insertJob(TENANT, JobStatus.RETRY_WAIT, NOW.minusSeconds(60), NOW.minus(Duration.ofHours(3)));
        UUID completed = insertJob(TENANT, JobStatus.COMPLETED, NOW.minusSeconds(30), NOW.minus(Duration.ofHours(4)));
        UUID dead = insertJob(TENANT, JobStatus.DEAD, NOW.minus(Duration.ofHours(6)), NOW.minus(Duration.ofHours(6)));
        UUID cancelled =
                insertJob(TENANT, JobStatus.CANCELLED, NOW.minus(Duration.ofHours(5)), NOW.minus(Duration.ofHours(5)));
        UUID other = insertJob(OTHER_TENANT, JobStatus.PENDING, NOW.minusSeconds(10), NOW.minusSeconds(10));

        insertEvent(pending, JobEventType.SUBMITTED, null, JobStatus.PENDING, NOW.minus(Duration.ofHours(2)));
        insertEvent(retry, JobEventType.SUBMITTED, null, JobStatus.PENDING, NOW.minus(Duration.ofHours(3)));
        insertEvent(
                retry,
                JobEventType.RETRY_SCHEDULED,
                JobStatus.RUNNING,
                JobStatus.RETRY_WAIT,
                NOW.minus(Duration.ofHours(1)));
        insertEvent(completed, JobEventType.SUBMITTED, null, JobStatus.PENDING, NOW.minus(Duration.ofHours(4)));
        insertEvent(completed, JobEventType.COMPLETED, JobStatus.RUNNING, JobStatus.COMPLETED, NOW.minusSeconds(30));
        insertEvent(dead, JobEventType.DEAD, JobStatus.RUNNING, JobStatus.DEAD, NOW.minus(Duration.ofHours(6)));
        insertEvent(
                cancelled,
                JobEventType.CANCELLED,
                JobStatus.PENDING,
                JobStatus.CANCELLED,
                NOW.minus(Duration.ofHours(5)));

        // Outside the 24-hour window.
        insertEvent(pending, JobEventType.SUBMITTED, null, JobStatus.PENDING, NOW.minus(Duration.ofHours(25)));

        // Another tenant must never contribute to the counts.
        insertEvent(other, JobEventType.SUBMITTED, null, JobStatus.PENDING, NOW.minusSeconds(10));
        insertEvent(other, JobEventType.COMPLETED, JobStatus.RUNNING, JobStatus.COMPLETED, NOW.minusSeconds(5));

        insertAttempt(completed, 1, NOW.minusSeconds(120), 100);
        insertAttempt(completed, 2, NOW.minusSeconds(60), 300);
        insertAttempt(pending, 1, NOW.minus(Duration.ofHours(25)), 9_999);
        insertAttempt(other, 1, NOW.minusSeconds(30), 500);

        DashboardSnapshot snapshot = dashboardRepository.snapshot(TENANT, SINCE, NOW);

        assertThat(snapshot.statusCounts())
                .containsEntry(JobStatus.PENDING, 1L)
                .containsEntry(JobStatus.RUNNING, 0L)
                .containsEntry(JobStatus.RETRY_WAIT, 1L)
                .containsEntry(JobStatus.COMPLETED, 1L)
                .containsEntry(JobStatus.DEAD, 1L)
                .containsEntry(JobStatus.CANCELLED, 1L);
        assertThat(snapshot.oldestDuePendingAt()).isEqualTo(NOW.minusSeconds(120));
        assertThat(snapshot.submittedSince()).isEqualTo(3);
        assertThat(snapshot.completedSince()).isEqualTo(1);
        assertThat(snapshot.deadSince()).isEqualTo(1);
        assertThat(snapshot.cancelledSince()).isEqualTo(1);
        assertThat(snapshot.retriesScheduledSince()).isEqualTo(1);
        assertThat(snapshot.averageAttemptDurationMs()).isEqualTo(200.0);

        DashboardSnapshot otherTenant = dashboardRepository.snapshot(OTHER_TENANT, SINCE, NOW);
        assertThat(otherTenant.statusCounts()).containsEntry(JobStatus.PENDING, 1L);
        assertThat(otherTenant.submittedSince()).isEqualTo(1);
        assertThat(otherTenant.completedSince()).isEqualTo(1);
        assertThat(otherTenant.averageAttemptDurationMs()).isEqualTo(500.0);

        DashboardSnapshot emptyTenant = dashboardRepository.snapshot("tenant-empty", SINCE, NOW);
        assertThat(emptyTenant.statusCounts().values()).containsOnly(0L);
        assertThat(emptyTenant.oldestDuePendingAt()).isNull();
        assertThat(emptyTenant.submittedSince()).isZero();
        assertThat(emptyTenant.averageAttemptDurationMs()).isNull();
    }

    @Test
    void reportsDueBacklogOnlyForPendingJobsThatAreAlreadyDue() {
        insertJob(TENANT, JobStatus.PENDING, NOW.plusSeconds(600), NOW.minusSeconds(30));
        insertJob(TENANT, JobStatus.RETRY_WAIT, NOW.minusSeconds(600), NOW.minus(Duration.ofHours(1)));

        DashboardSnapshot snapshot = dashboardRepository.snapshot(TENANT, SINCE, NOW);

        assertThat(snapshot.oldestDuePendingAt()).isNull();
    }

    @Test
    void groupsActivityIntoUtcHourlyBucketsAndExcludesOtherTenants() {
        UUID job = insertJob(TENANT, JobStatus.PENDING, NOW.minus(Duration.ofHours(6)), NOW.minus(Duration.ofHours(6)));
        UUID other = insertJob(
                OTHER_TENANT, JobStatus.PENDING, NOW.minus(Duration.ofHours(6)), NOW.minus(Duration.ofHours(6)));

        insertEvent(job, JobEventType.SUBMITTED, null, JobStatus.PENDING, Instant.parse("2026-05-01T05:10:00Z"));
        insertEvent(
                job,
                JobEventType.COMPLETED,
                JobStatus.RUNNING,
                JobStatus.COMPLETED,
                Instant.parse("2026-05-01T05:20:00Z"));
        insertEvent(job, JobEventType.DEAD, JobStatus.RUNNING, JobStatus.DEAD, Instant.parse("2026-05-01T05:30:00Z"));
        insertEvent(job, JobEventType.SUBMITTED, null, JobStatus.PENDING, Instant.parse("2026-05-01T10:05:00Z"));
        insertEvent(
                job,
                JobEventType.RETRY_SCHEDULED,
                JobStatus.RUNNING,
                JobStatus.RETRY_WAIT,
                Instant.parse("2026-05-01T10:10:00Z"));

        // Before the requested window.
        insertEvent(job, JobEventType.SUBMITTED, null, JobStatus.PENDING, Instant.parse("2026-05-01T04:00:00Z"));
        // Another tenant.
        insertEvent(other, JobEventType.SUBMITTED, null, JobStatus.PENDING, Instant.parse("2026-05-01T05:15:00Z"));

        List<ActivityBucket> buckets = dashboardRepository.activity(TENANT, Instant.parse("2026-05-01T04:30:00Z"), NOW);

        assertThat(buckets).hasSize(2);
        assertThat(buckets.get(0).bucketStart()).isEqualTo(Instant.parse("2026-05-01T05:00:00Z"));
        assertThat(buckets.get(0).submitted()).isEqualTo(1);
        assertThat(buckets.get(0).completed()).isEqualTo(1);
        assertThat(buckets.get(0).dead()).isEqualTo(1);
        assertThat(buckets.get(0).cancelled()).isZero();
        assertThat(buckets.get(0).retriesScheduled()).isZero();

        assertThat(buckets.get(1).bucketStart()).isEqualTo(Instant.parse("2026-05-01T10:00:00Z"));
        assertThat(buckets.get(1).submitted()).isEqualTo(1);
        assertThat(buckets.get(1).completed()).isZero();
        assertThat(buckets.get(1).dead()).isZero();
        assertThat(buckets.get(1).retriesScheduled()).isEqualTo(1);
    }

    private UUID insertJob(String tenantId, JobStatus status, Instant nextExecutionAt, Instant createdAt) {
        UUID id = UUID.randomUUID();
        Instant completedAt = status.isTerminal() ? createdAt.plusSeconds(5) : null;
        jdbc.sql("""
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
                .param("tenantId", tenantId)
                .param("payload", "{\"recipient\":\"user@example.com\",\"subject\":\"Test\"}")
                .param("payloadHash", "hash-" + id)
                .param("status", status.name())
                .param("nextExecutionAt", timestamp(nextExecutionAt))
                .param("createdAt", timestamp(createdAt))
                .param(
                        "startedAt",
                        status == JobStatus.PENDING || status == JobStatus.RETRY_WAIT ? null : timestamp(createdAt))
                .param("completedAt", completedAt == null ? null : timestamp(completedAt))
                .update();
        return id;
    }

    private void insertEvent(
            UUID jobId, JobEventType type, JobStatus previousState, JobStatus newState, Instant occurredAt) {
        jdbc.sql("""
                        INSERT INTO job_events (job_id, event_type, previous_state, new_state, occurred_at)
                        VALUES (:jobId, :eventType, :previousState, :newState, :occurredAt)
                        """)
                .param("jobId", jobId)
                .param("eventType", type.name())
                .param("previousState", previousState == null ? null : previousState.name())
                .param("newState", newState == null ? null : newState.name())
                .param("occurredAt", timestamp(occurredAt))
                .update();
    }

    private void insertAttempt(UUID jobId, int attemptNumber, Instant finishedAt, long durationMs) {
        jdbc.sql("""
                        INSERT INTO job_attempts (
                            id, job_id, attempt_number, worker_id, claim_generation,
                            started_at, finished_at, outcome, duration_ms
                        ) VALUES (
                            :id, :jobId, :attemptNumber, 'worker-1', 1,
                            :startedAt, :finishedAt, 'SUCCEEDED', :durationMs
                        )
                        """)
                .param("id", UUID.randomUUID())
                .param("jobId", jobId)
                .param("attemptNumber", attemptNumber)
                .param("startedAt", timestamp(finishedAt.minusMillis(durationMs)))
                .param("finishedAt", timestamp(finishedAt))
                .param("durationMs", durationMs)
                .update();
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
