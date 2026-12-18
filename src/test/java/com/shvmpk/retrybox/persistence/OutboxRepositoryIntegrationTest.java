package com.shvmpk.retrybox.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shvmpk.retrybox.job.DuplicateIdempotencyKeyException;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.ClaimedJob;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobCompletion;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.outbox.OutboxEvent;
import com.shvmpk.retrybox.outbox.OutboxEvents;
import com.shvmpk.retrybox.outbox.OutboxPendingSnapshot;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import com.shvmpk.retrybox.platform.JsonCodec;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(properties = {"retrybox.worker.enabled=false", "retrybox.messaging.enabled=false"})
class OutboxRepositoryIntegrationTest extends PostgresTestSupport {

    private static final Instant NOW = Instant.parse("2026-05-01T10:00:00Z");
    private static final Duration PUBLISHER_LEASE = Duration.ofSeconds(30);

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private JsonCodec jsonCodec;

    @Autowired
    private JdbcClient jdbcClient;

    @Test
    void claimsOnlyDueEventsAndHoldsThePublisherLease() {
        OutboxEvent first = event(NOW.minusSeconds(1), NOW.minusSeconds(1), "first");
        OutboxEvent second = event(NOW, NOW, "second");
        OutboxEvent future = event(NOW.plusSeconds(60), NOW.plusSeconds(60), "future");
        outboxRepository.append(first);
        outboxRepository.append(second);
        outboxRepository.append(future);

        List<OutboxEvent> claimed = outboxRepository.claimPending(NOW, PUBLISHER_LEASE, 1);

        assertThat(claimed).singleElement().satisfies(event -> {
            assertThat(event.id()).isEqualTo(first.id());
            assertThat(event.attempts()).isEqualTo(1);
            assertThat(event.nextAttemptAt()).isEqualTo(NOW.plus(PUBLISHER_LEASE));
        });
        assertThat(outboxRepository.claimPending(NOW, PUBLISHER_LEASE, 10))
                .singleElement()
                .extracting(OutboxEvent::id)
                .isEqualTo(second.id());
        assertThat(outboxRepository.claimPending(NOW, PUBLISHER_LEASE, 10)).isEmpty();

        List<OutboxEvent> afterLease = outboxRepository.claimPending(NOW.plus(PUBLISHER_LEASE), PUBLISHER_LEASE, 10);
        assertThat(afterLease).extracting(OutboxEvent::id).containsExactlyInAnyOrder(first.id(), second.id());
        assertThat(afterLease).allSatisfy(event -> {
            assertThat(event.publishedAt()).isNull();
            assertThat(event.attempts()).isEqualTo(2);
        });
    }

    @Test
    void marksPublishedEventsAsTerminalAndRetriesFailedEvents() {
        OutboxEvent published = event(NOW, NOW, "published");
        OutboxEvent failed = event(NOW, NOW, "failed");
        outboxRepository.append(published);
        outboxRepository.append(failed);
        outboxRepository.claimPending(NOW, PUBLISHER_LEASE, 10);

        outboxRepository.markPublished(published.id(), NOW);
        Instant retryAt = NOW.plusSeconds(5);
        outboxRepository.markFailed(failed.id(), retryAt, "broker unavailable");

        assertThat(outboxRepository.countPending()).isEqualTo(1);
        assertThat(outboxRepository.claimPending(NOW.plusSeconds(1), PUBLISHER_LEASE, 10))
                .isEmpty();

        List<OutboxEvent> retried = outboxRepository.claimPending(retryAt, PUBLISHER_LEASE, 10);
        assertThat(retried).singleElement().satisfies(event -> {
            assertThat(event.id()).isEqualTo(failed.id());
            assertThat(event.attempts()).isEqualTo(2);
        });
    }

    @Test
    void reportsOldestUnpublishedOutboxCreatedAt() {
        assertThat(outboxRepository.oldestPendingCreatedAt()).isEmpty();

        OutboxEvent oldest = event(NOW, NOW.minusSeconds(120), "oldest");
        OutboxEvent newer = event(NOW, NOW.minusSeconds(30), "newer");
        outboxRepository.append(oldest);
        outboxRepository.append(newer);

        assertThat(outboxRepository.oldestPendingCreatedAt()).contains(NOW.minusSeconds(120));

        outboxRepository.markPublished(oldest.id(), NOW);
        assertThat(outboxRepository.oldestPendingCreatedAt()).contains(NOW.minusSeconds(30));

        outboxRepository.markPublished(newer.id(), NOW);
        assertThat(outboxRepository.oldestPendingCreatedAt()).isEmpty();
    }

    @Test
    void readsPendingCountAndOldestTimestampInOneSnapshot() {
        assertThat(outboxRepository.pendingSnapshot()).isEqualTo(new OutboxPendingSnapshot(0, null));

        OutboxEvent oldest = event(NOW, NOW.minusSeconds(120), "oldest");
        OutboxEvent newer = event(NOW, NOW.minusSeconds(30), "newer");
        outboxRepository.append(oldest);
        outboxRepository.append(newer);

        assertThat(outboxRepository.pendingSnapshot()).isEqualTo(new OutboxPendingSnapshot(2, NOW.minusSeconds(120)));

        outboxRepository.markPublished(oldest.id(), NOW);
        assertThat(outboxRepository.pendingSnapshot()).isEqualTo(new OutboxPendingSnapshot(1, NOW.minusSeconds(30)));
    }

    @Test
    void submissionWritesJobAndOutboxAtomically() {
        Job job = insertJob("atomic-submission");

        assertThat(outboxRepository.countPending()).isEqualTo(1);
        assertThat(outboxEvent(job.id())).satisfies(event -> {
            assertThat(event.eventType()).isEqualTo(OutboxEvents.JOB_READY);
            assertThat(event.aggregateId()).isEqualTo(job.id());
            assertThat(event.payload()).contains("SUBMITTED");
        });
    }

    @Test
    void duplicateSubmissionDoesNotCreateAnOrphanedOutboxEvent() {
        Job job = insertJob("atomic-duplicate");
        long before = countOutbox();

        Job duplicate = JobFixtures.job(
                UUID.randomUUID(),
                JobType.EMAIL_NOTIFICATION,
                job.payload(),
                JobStatus.PENDING,
                0,
                5,
                NOW,
                NOW,
                job.idempotencyKey(),
                null,
                null,
                0L);

        assertThatThrownBy(() -> jobRepository.insert(duplicate, submittedEvent(duplicate)))
                .isInstanceOf(DuplicateIdempotencyKeyException.class);
        assertThat(countOutbox()).isEqualTo(before);
        assertThat(outboxRepository.countPending()).isEqualTo(1);
    }

    @Test
    void claimReleasePromotesRetryAndManualRetryAllRecordOutboxEvents() {
        Job released = insertJob("release");
        ClaimedJob claim = jobRepository
                .claimById(released.id(), NOW, "worker-a", PUBLISHER_LEASE)
                .orElseThrow();
        jobRepository.releaseClaim(released.id(), claim.job().claimGeneration(), "worker-a", NOW);
        assertThat(outboxReasons(released.id())).contains("SUBMITTED", "CLAIM_RELEASED");

        Job retried = insertJob("retry-promotion");
        ClaimedJob retryClaim = jobRepository
                .claimById(retried.id(), NOW, "worker-a", PUBLISHER_LEASE)
                .orElseThrow();
        Instant retryAt = NOW.plusSeconds(5);
        jobRepository.complete(new JobCompletion(
                retried.id(),
                retryClaim.job().claimGeneration(),
                "worker-a",
                retryClaim.attemptId(),
                JobStatus.RETRY_WAIT,
                NOW,
                retryAt,
                "RuntimeException: simulated failure",
                "RuntimeException",
                "simulated failure",
                AttemptOutcome.FAILED,
                Duration.ofMillis(10),
                NOW));
        jobRepository.promoteDueRetries(retryAt, 10);
        assertThat(outboxReasons(retried.id())).contains("SUBMITTED", "RETRY_PROMOTED");

        Job manual = insertJob("manual-retry");
        ClaimedJob manualClaim = jobRepository
                .claimById(manual.id(), NOW, "worker-a", PUBLISHER_LEASE)
                .orElseThrow();
        jobRepository.complete(new JobCompletion(
                manual.id(),
                manualClaim.job().claimGeneration(),
                "worker-a",
                manualClaim.attemptId(),
                JobStatus.DEAD,
                NOW,
                null,
                "PermanentJobException: invalid",
                "PermanentJobException",
                "invalid",
                AttemptOutcome.FAILED,
                Duration.ofMillis(10),
                NOW));
        jobRepository.manualRetry(manual.id(), JobFixtures.TENANT, NOW, 3);
        assertThat(outboxReasons(manual.id())).contains("SUBMITTED", "MANUAL_RETRY");
    }

    private Job insertJob(String idempotencyKey) {
        Job job = JobFixtures.job(
                UUID.randomUUID(),
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"user@example.com\",\"subject\":\"Welcome\"}",
                JobStatus.PENDING,
                0,
                5,
                NOW,
                NOW,
                idempotencyKey,
                null,
                null,
                0L);
        return jobRepository.insert(job, submittedEvent(job));
    }

    private OutboxEvent event(Instant availableAt, Instant createdAt, String reason) {
        UUID jobId = UUID.randomUUID();
        return OutboxEvents.jobReady(
                jobId,
                JobType.EMAIL_NOTIFICATION.name(),
                JobFixtures.TENANT,
                availableAt,
                createdAt,
                reason,
                jsonCodec);
    }

    private com.shvmpk.retrybox.job.domain.JobEvent submittedEvent(Job job) {
        return new com.shvmpk.retrybox.job.domain.JobEvent(
                null, job.id(), "SUBMITTED", null, JobStatus.PENDING, NOW, "{}");
    }

    private long countOutbox() {
        return jdbcClient
                .sql("SELECT count(*) FROM outbox_events")
                .query(Long.class)
                .single();
    }

    private OutboxEvent outboxEvent(UUID jobId) {
        return jdbcClient
                .sql("""
                        SELECT id, aggregate_type, aggregate_id, event_type, payload::text AS payload,
                               available_at, created_at, published_at, attempts, next_attempt_at, last_error
                        FROM outbox_events
                        WHERE aggregate_id = :jobId
                        """)
                .param("jobId", jobId)
                .query((rs, rowNum) -> new OutboxEvent(
                        rs.getObject("id", UUID.class),
                        rs.getString("aggregate_type"),
                        rs.getObject("aggregate_id", UUID.class),
                        rs.getString("event_type"),
                        rs.getString("payload"),
                        rs.getObject("available_at", java.time.OffsetDateTime.class)
                                .toInstant(),
                        rs.getObject("created_at", java.time.OffsetDateTime.class)
                                .toInstant(),
                        rs.getObject("published_at", java.time.OffsetDateTime.class) == null
                                ? null
                                : rs.getObject("published_at", java.time.OffsetDateTime.class)
                                        .toInstant(),
                        rs.getInt("attempts"),
                        rs.getObject("next_attempt_at", java.time.OffsetDateTime.class)
                                .toInstant(),
                        rs.getString("last_error")))
                .single();
    }

    private List<String> outboxReasons(UUID jobId) {
        return jdbcClient
                .sql("SELECT payload->>'reason' FROM outbox_events WHERE aggregate_id = :jobId")
                .param("jobId", jobId)
                .query(String.class)
                .list();
    }
}
