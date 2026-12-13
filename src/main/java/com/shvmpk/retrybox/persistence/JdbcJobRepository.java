package com.shvmpk.retrybox.persistence;

import com.shvmpk.retrybox.job.DuplicateIdempotencyKeyException;
import com.shvmpk.retrybox.job.JobFilter;
import com.shvmpk.retrybox.job.JobPage;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.ClaimedJob;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobAttempt;
import com.shvmpk.retrybox.job.domain.JobCompletion;
import com.shvmpk.retrybox.job.domain.JobEvent;
import com.shvmpk.retrybox.job.domain.JobEventType;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.job.domain.LeaseRenewal;
import com.shvmpk.retrybox.outbox.OutboxEvents;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import com.shvmpk.retrybox.platform.JsonCodec;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcJobRepository implements JobRepository {

    private static final String JOB_COLUMNS = """
            id, tenant_id, job_type, payload::text AS payload, payload_schema_version, payload_hash,
            status, priority, attempt_count, max_attempts, next_execution_at, created_at, updated_at,
            started_at, completed_at, locked_by, lease_expires_at, claim_generation, idempotency_key,
            cancel_requested_at, last_error, version
            """;

    private static final RowMapper<Job> JOB_MAPPER = JdbcJobRepository::mapJob;
    private static final RowMapper<JobAttempt> ATTEMPT_MAPPER = JdbcJobRepository::mapAttempt;
    private static final RowMapper<JobEvent> EVENT_MAPPER = JdbcJobRepository::mapEvent;

    private final JdbcClient jdbc;
    private final JsonCodec jsonCodec;
    private final OutboxRepository outboxRepository;

    public JdbcJobRepository(JdbcClient jdbc, JsonCodec jsonCodec, OutboxRepository outboxRepository) {
        this.jdbc = jdbc;
        this.jsonCodec = jsonCodec;
        this.outboxRepository = outboxRepository;
    }

    @Override
    @Transactional
    public Job insert(Job job, JobEvent event) {
        Map<String, Object> params = new HashMap<>();
        params.put("id", job.id());
        params.put("tenantId", job.tenantId());
        params.put("jobType", job.type().name());
        params.put("payload", job.payload());
        params.put("payloadSchemaVersion", job.payloadSchemaVersion());
        params.put("payloadHash", job.payloadHash());
        params.put("status", job.status().name());
        params.put("priority", job.priority());
        params.put("attemptCount", job.attemptCount());
        params.put("maxAttempts", job.maxAttempts());
        params.put("nextExecutionAt", timestamp(job.nextExecutionAt()));
        params.put("createdAt", timestamp(job.createdAt()));
        params.put("updatedAt", timestamp(job.updatedAt()));
        params.put("idempotencyKey", job.idempotencyKey());
        params.put("version", job.version());

        List<Job> inserted = jdbc.sql("""
                        INSERT INTO jobs (
                            id, tenant_id, job_type, payload, payload_schema_version, payload_hash,
                            status, priority, attempt_count, max_attempts, next_execution_at,
                            created_at, updated_at, idempotency_key, version
                        ) VALUES (
                            :id, :tenantId, :jobType, CAST(:payload AS jsonb), :payloadSchemaVersion,
                            :payloadHash, :status, :priority, :attemptCount, :maxAttempts,
                            :nextExecutionAt, :createdAt, :updatedAt, :idempotencyKey, :version
                        )
                        ON CONFLICT DO NOTHING
                        RETURNING %s
                        """.formatted(JOB_COLUMNS))
                .params(params)
                .query(JOB_MAPPER)
                .list();

        if (inserted.isEmpty()) {
            throw new DuplicateIdempotencyKeyException(null);
        }

        insertEvent(event);
        Job jobInserted = inserted.get(0);
        outboxRepository.append(OutboxEvents.jobReady(
                jobInserted.id(),
                jobInserted.type().name(),
                jobInserted.tenantId(),
                jobInserted.nextExecutionAt(),
                job.createdAt(),
                "SUBMITTED",
                jsonCodec));
        return jobInserted;
    }

    @Override
    public Optional<Job> findById(UUID id) {
        return jdbc.sql("SELECT " + JOB_COLUMNS + " FROM jobs WHERE id = :id")
                .param("id", id)
                .query(JOB_MAPPER)
                .optional();
    }

    @Override
    public Optional<Job> findByIdAndTenant(UUID id, String tenantId) {
        return jdbc.sql("SELECT " + JOB_COLUMNS + " FROM jobs WHERE id = :id AND tenant_id = :tenantId")
                .param("id", id)
                .param("tenantId", tenantId)
                .query(JOB_MAPPER)
                .optional();
    }

    @Override
    public Optional<Job> findByTenantAndIdempotencyKey(String tenantId, String idempotencyKey) {
        return jdbc.sql("""
                        SELECT %s
                        FROM jobs
                        WHERE tenant_id = :tenantId AND idempotency_key = :idempotencyKey
                        """.formatted(JOB_COLUMNS))
                .param("tenantId", tenantId)
                .param("idempotencyKey", idempotencyKey)
                .query(JOB_MAPPER)
                .optional();
    }

    @Override
    public JobPage findPage(JobFilter filter) {
        Map<String, Object> params = new HashMap<>();
        List<String> conditions = new ArrayList<>();
        conditions.add("tenant_id = :tenantId");
        params.put("tenantId", filter.tenantId());

        if (filter.status() != null) {
            conditions.add("status = :status");
            params.put("status", filter.status().name());
        }
        if (filter.type() != null) {
            conditions.add("job_type = :jobType");
            params.put("jobType", filter.type().name());
        }

        String where = String.join(" AND ", conditions);
        long total = jdbc.sql("SELECT count(*) FROM jobs WHERE " + where)
                .params(params)
                .query(Long.class)
                .single();

        params.put("limit", filter.size());
        params.put("offset", filter.offset());
        List<Job> items = jdbc.sql("SELECT " + JOB_COLUMNS + " FROM jobs WHERE " + where
                        + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset")
                .params(params)
                .query(JOB_MAPPER)
                .list();

        return new JobPage(items, total, filter.page(), filter.size());
    }

    @Override
    @Transactional
    public Optional<ClaimedJob> claimNext(Instant now, String workerId, Duration leaseDuration) {
        Map<String, Object> params = new HashMap<>();
        params.put("now", timestamp(now));
        params.put("leaseUntil", timestamp(now.plus(leaseDuration)));
        params.put("workerId", workerId);

        List<Job> claimed = jdbc.sql("""
                        WITH candidate AS (
                            SELECT id
                            FROM jobs
                            WHERE status = 'PENDING'
                              AND next_execution_at <= :now
                              AND attempt_count < max_attempts
                            ORDER BY priority ASC, next_execution_at ASC, created_at ASC
                            LIMIT 1
                            FOR UPDATE SKIP LOCKED
                        )
                        UPDATE jobs j
                        SET status = 'RUNNING',
                            locked_by = :workerId,
                            lease_expires_at = :leaseUntil,
                            started_at = COALESCE(j.started_at, :now),
                            updated_at = :now,
                            attempt_count = j.attempt_count + 1,
                            claim_generation = j.claim_generation + 1,
                            version = j.version + 1
                        FROM candidate c
                        WHERE j.id = c.id
                        RETURNING j.*
                        """).params(params).query(JOB_MAPPER).list();

        return claimed.stream().findFirst().map(job -> recordClaim(job, workerId, now));
    }

    @Override
    @Transactional
    public Optional<ClaimedJob> claimById(UUID jobId, Instant now, String workerId, Duration leaseDuration) {
        List<Job> claimed = jdbc.sql("""
                        UPDATE jobs
                        SET status = 'RUNNING',
                            locked_by = :workerId,
                            lease_expires_at = :leaseUntil,
                            started_at = COALESCE(started_at, :now),
                            updated_at = :now,
                            attempt_count = attempt_count + 1,
                            claim_generation = claim_generation + 1,
                            version = version + 1
                        WHERE id = :jobId
                          AND status = 'PENDING'
                          AND next_execution_at <= :now
                          AND attempt_count < max_attempts
                        RETURNING *
                        """)
                .param("jobId", jobId)
                .param("now", timestamp(now))
                .param("leaseUntil", timestamp(now.plus(leaseDuration)))
                .param("workerId", workerId)
                .query(JOB_MAPPER)
                .list();

        return claimed.stream().findFirst().map(job -> recordClaim(job, workerId, now));
    }

    private ClaimedJob recordClaim(Job job, String workerId, Instant now) {
        UUID attemptId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO job_attempts (
                            id, job_id, attempt_number, worker_id, claim_generation, started_at
                        ) VALUES (
                            :id, :jobId, :attemptNumber, :workerId, :claimGeneration, :startedAt
                        )
                        """)
                .param("id", attemptId)
                .param("jobId", job.id())
                .param("attemptNumber", job.attemptCount())
                .param("workerId", workerId)
                .param("claimGeneration", job.claimGeneration())
                .param("startedAt", timestamp(now))
                .update();

        insertEvent(new JobEvent(
                null,
                job.id(),
                JobEventType.CLAIMED.name(),
                JobStatus.PENDING,
                JobStatus.RUNNING,
                now,
                jsonCodec.metadata(Map.of(
                        "workerId",
                        workerId,
                        "attemptNumber",
                        job.attemptCount(),
                        "claimGeneration",
                        job.claimGeneration()))));

        return new ClaimedJob(job, attemptId, job.attemptCount());
    }

    @Override
    @Transactional
    public boolean complete(JobCompletion completion) {
        Instant completedAt = completion.nextStatus().isTerminal() ? completion.completedAt() : null;
        int updated = jdbc.sql("""
                        UPDATE jobs
                        SET status = :nextStatus,
                            completed_at = :completedAt,
                            next_execution_at = COALESCE(:nextExecutionAt, next_execution_at),
                            last_error = :lastError,
                            locked_by = NULL,
                            lease_expires_at = NULL,
                            updated_at = :now,
                            version = version + 1
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND claim_generation = :claimGeneration
                          AND locked_by = :workerId
                        """)
                .param("nextStatus", completion.nextStatus().name())
                .param("completedAt", timestamp(completedAt))
                .param("nextExecutionAt", timestamp(completion.nextExecutionAt()))
                .param("lastError", completion.lastError())
                .param("now", timestamp(completion.now()))
                .param("jobId", completion.jobId())
                .param("claimGeneration", completion.claimGeneration())
                .param("workerId", completion.workerId())
                .update();

        if (updated == 0) {
            markAttemptStaleInternal(
                    completion.jobId(),
                    completion.claimGeneration(),
                    completion.now(),
                    "ownership lost before completion");
            insertEvent(new JobEvent(
                    null,
                    completion.jobId(),
                    JobEventType.STALE_RESULT_REJECTED.name(),
                    JobStatus.RUNNING,
                    null,
                    completion.now(),
                    jsonCodec.metadata(Map.of(
                            "workerId",
                            completion.workerId(),
                            "claimGeneration",
                            completion.claimGeneration(),
                            "attemptId",
                            completion.attemptId().toString(),
                            "reason",
                            "ownership lost before completion"))));
            return false;
        }

        finalizeAttempt(completion);

        JobEventType eventType = switch (completion.nextStatus()) {
            case COMPLETED -> JobEventType.COMPLETED;
            case RETRY_WAIT -> JobEventType.RETRY_SCHEDULED;
            case DEAD -> JobEventType.DEAD;
            case CANCELLED -> JobEventType.CANCELLED;
            default -> throw new IllegalStateException("Unexpected completion status " + completion.nextStatus());
        };

        insertEvent(new JobEvent(
                null,
                completion.jobId(),
                eventType.name(),
                JobStatus.RUNNING,
                completion.nextStatus(),
                completion.now(),
                jsonCodec.metadata(Map.of(
                        "workerId",
                        completion.workerId(),
                        "claimGeneration",
                        completion.claimGeneration(),
                        "attemptId",
                        completion.attemptId().toString(),
                        "attemptOutcome",
                        completion.attemptOutcome().name(),
                        "errorType",
                        completion.errorType() == null ? "" : completion.errorType(),
                        "errorMessage",
                        completion.errorMessage() == null ? "" : completion.errorMessage(),
                        "executionDurationMs",
                        completion.executionDuration().toMillis()))));

        return true;
    }

    @Override
    @Transactional
    public LeaseRenewal renewLease(
            UUID jobId, long claimGeneration, String workerId, Instant leaseExpiresAt, Instant now) {
        List<Boolean> cancellation = jdbc.sql("""
                        UPDATE jobs
                        SET lease_expires_at = :leaseExpiresAt,
                            updated_at = :now
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND claim_generation = :claimGeneration
                          AND locked_by = :workerId
                        RETURNING cancel_requested_at
                        """)
                .param("leaseExpiresAt", timestamp(leaseExpiresAt))
                .param("now", timestamp(now))
                .param("jobId", jobId)
                .param("claimGeneration", claimGeneration)
                .param("workerId", workerId)
                .query((rs, rowNum) -> rs.getObject("cancel_requested_at", OffsetDateTime.class) != null)
                .list();

        if (cancellation.isEmpty()) {
            return LeaseRenewal.fenced();
        }
        return LeaseRenewal.renewed(cancellation.get(0));
    }

    @Override
    @Transactional
    public void markAttemptStale(UUID jobId, long claimGeneration, Instant now, String reason) {
        markAttemptStaleInternal(jobId, claimGeneration, now, reason);
    }

    @Override
    @Transactional
    public Optional<Job> releaseClaim(UUID jobId, long claimGeneration, String workerId, Instant now) {
        List<Job> released = jdbc.sql("""
                        UPDATE jobs
                        SET status = 'PENDING',
                            locked_by = NULL,
                            lease_expires_at = NULL,
                            updated_at = :now,
                            version = version + 1
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND claim_generation = :claimGeneration
                          AND locked_by = :workerId
                        RETURNING %s
                        """.formatted(JOB_COLUMNS))
                .param("now", timestamp(now))
                .param("jobId", jobId)
                .param("claimGeneration", claimGeneration)
                .param("workerId", workerId)
                .query(JOB_MAPPER)
                .list();

        if (released.isEmpty()) {
            return Optional.empty();
        }

        jdbc.sql("""
                        UPDATE job_attempts
                        SET finished_at = :now,
                            outcome = 'ABANDONED',
                            error_type = 'CLAIM_RELEASED',
                            error_message = :reason
                        WHERE job_id = :jobId
                          AND claim_generation = :claimGeneration
                          AND outcome IS NULL
                        """)
                .param("now", timestamp(now))
                .param("reason", "Claim released before execution")
                .param("jobId", jobId)
                .param("claimGeneration", claimGeneration)
                .update();

        insertEvent(new JobEvent(
                null,
                jobId,
                JobEventType.CLAIM_RELEASED.name(),
                JobStatus.RUNNING,
                JobStatus.PENDING,
                now,
                jsonCodec.metadata(Map.of("workerId", workerId, "claimGeneration", claimGeneration))));

        Job releasedJob = released.get(0);
        outboxRepository.append(OutboxEvents.jobReady(
                releasedJob.id(),
                releasedJob.type().name(),
                releasedJob.tenantId(),
                now,
                now,
                "CLAIM_RELEASED",
                jsonCodec));

        return Optional.of(releasedJob);
    }

    @Override
    @Transactional
    public List<Job> recoverExpiredLeases(Instant now, int batchSize) {
        List<Job> expired = jdbc.sql("""
                        SELECT %s
                        FROM jobs
                        WHERE status = 'RUNNING' AND lease_expires_at < :now
                        ORDER BY lease_expires_at ASC
                        LIMIT :batchSize
                        FOR UPDATE SKIP LOCKED
                        """.formatted(JOB_COLUMNS))
                .param("now", timestamp(now))
                .param("batchSize", batchSize)
                .query(JOB_MAPPER)
                .list();

        List<Job> recovered = new ArrayList<>();
        for (Job job : expired) {
            JobStatus nextStatus;
            if (job.isCancellationRequested()) {
                nextStatus = JobStatus.CANCELLED;
            } else if (job.attemptCount() >= job.maxAttempts()) {
                nextStatus = JobStatus.DEAD;
            } else {
                nextStatus = JobStatus.PENDING;
            }
            Instant completedAt = nextStatus.isTerminal() ? now : null;
            List<Job> updated = jdbc.sql("""
                            UPDATE jobs
                            SET status = :nextStatus,
                                completed_at = :completedAt,
                                locked_by = NULL,
                                lease_expires_at = NULL,
                                next_execution_at = :now,
                                updated_at = :now,
                                claim_generation = claim_generation + 1,
                                version = version + 1,
                                last_error = :lastError
                            WHERE id = :jobId
                              AND status = 'RUNNING'
                              AND claim_generation = :claimGeneration
                            RETURNING %s
                            """.formatted(JOB_COLUMNS))
                    .param("nextStatus", nextStatus.name())
                    .param("completedAt", timestamp(completedAt))
                    .param("now", timestamp(now))
                    .param("lastError", "Lease expired before completion")
                    .param("jobId", job.id())
                    .param("claimGeneration", job.claimGeneration())
                    .query(JOB_MAPPER)
                    .list();

            if (updated.isEmpty()) {
                continue;
            }

            jdbc.sql("""
                            UPDATE job_attempts
                            SET finished_at = :now,
                                outcome = 'ABANDONED',
                                error_type = 'LEASE_EXPIRED',
                                error_message = :reason
                            WHERE job_id = :jobId
                              AND claim_generation = :claimGeneration
                              AND outcome IS NULL
                            """)
                    .param("now", timestamp(now))
                    .param("reason", "Lease expired before completion")
                    .param("jobId", job.id())
                    .param("claimGeneration", job.claimGeneration())
                    .update();

            insertEvent(new JobEvent(
                    null,
                    job.id(),
                    JobEventType.LEASE_EXPIRED.name(),
                    JobStatus.RUNNING,
                    nextStatus,
                    now,
                    jsonCodec.metadata(Map.of(
                            "workerId",
                            job.lockedBy() == null ? "" : job.lockedBy(),
                            "attemptNumber",
                            job.attemptCount(),
                            "claimGeneration",
                            job.claimGeneration(),
                            "nextStatus",
                            nextStatus.name()))));

            Job recoveredJob = updated.get(0);
            if (nextStatus == JobStatus.PENDING) {
                outboxRepository.append(OutboxEvents.jobReady(
                        recoveredJob.id(),
                        recoveredJob.type().name(),
                        recoveredJob.tenantId(),
                        now,
                        now,
                        "LEASE_RECOVERED",
                        jsonCodec));
            }
            recovered.add(recoveredJob);
        }
        return recovered;
    }

    @Override
    @Transactional
    public List<Job> promoteDueRetries(Instant now, int batchSize) {
        List<Job> due = jdbc.sql("""
                        SELECT %s
                        FROM jobs
                        WHERE status = 'RETRY_WAIT' AND next_execution_at <= :now
                        ORDER BY next_execution_at ASC
                        LIMIT :batchSize
                        FOR UPDATE SKIP LOCKED
                        """.formatted(JOB_COLUMNS))
                .param("now", timestamp(now))
                .param("batchSize", batchSize)
                .query(JOB_MAPPER)
                .list();

        List<Job> promoted = new ArrayList<>();
        for (Job job : due) {
            List<Job> updated = jdbc.sql("""
                            UPDATE jobs
                            SET status = 'PENDING',
                                updated_at = :now,
                                version = version + 1
                            WHERE id = :jobId
                              AND status = 'RETRY_WAIT'
                            RETURNING %s
                            """.formatted(JOB_COLUMNS))
                    .param("now", timestamp(now))
                    .param("jobId", job.id())
                    .query(JOB_MAPPER)
                    .list();

            if (updated.isEmpty()) {
                continue;
            }

            insertEvent(new JobEvent(
                    null,
                    job.id(),
                    JobEventType.RETRY_PROMOTED.name(),
                    JobStatus.RETRY_WAIT,
                    JobStatus.PENDING,
                    now,
                    jsonCodec.metadata(Map.of("attemptCount", job.attemptCount()))));

            Job promotedJob = updated.get(0);
            outboxRepository.append(OutboxEvents.jobReady(
                    promotedJob.id(),
                    promotedJob.type().name(),
                    promotedJob.tenantId(),
                    now,
                    now,
                    "RETRY_PROMOTED",
                    jsonCodec));
            promoted.add(promotedJob);
        }
        return promoted;
    }

    @Override
    @Transactional
    public Optional<Job> cancelPendingOrRetryWait(UUID jobId, String tenantId, Instant now) {
        Optional<Job> current = findByIdAndTenant(jobId, tenantId);
        if (current.isEmpty()
                || (current.get().status() != JobStatus.PENDING && current.get().status() != JobStatus.RETRY_WAIT)) {
            return Optional.empty();
        }

        List<Job> cancelled = jdbc.sql("""
                        UPDATE jobs
                        SET status = 'CANCELLED',
                            completed_at = :now,
                            locked_by = NULL,
                            lease_expires_at = NULL,
                            updated_at = :now,
                            version = version + 1
                        WHERE id = :jobId
                          AND tenant_id = :tenantId
                          AND status IN ('PENDING', 'RETRY_WAIT')
                        RETURNING %s
                        """.formatted(JOB_COLUMNS))
                .param("now", timestamp(now))
                .param("jobId", jobId)
                .param("tenantId", tenantId)
                .query(JOB_MAPPER)
                .list();

        if (cancelled.isEmpty()) {
            return Optional.empty();
        }

        insertEvent(new JobEvent(
                null,
                jobId,
                JobEventType.CANCELLED.name(),
                current.get().status(),
                JobStatus.CANCELLED,
                now,
                jsonCodec.metadata(Map.of("reason", "Cancellation requested by client"))));
        return Optional.of(cancelled.get(0));
    }

    @Override
    @Transactional
    public Optional<Job> requestCancellation(UUID jobId, String tenantId, Instant now) {
        List<Job> cancelled = jdbc.sql("""
                        UPDATE jobs
                        SET cancel_requested_at = :now,
                            updated_at = :now,
                            version = version + 1
                        WHERE id = :jobId
                          AND tenant_id = :tenantId
                          AND status = 'RUNNING'
                          AND cancel_requested_at IS NULL
                        RETURNING %s
                        """.formatted(JOB_COLUMNS))
                .param("now", timestamp(now))
                .param("jobId", jobId)
                .param("tenantId", tenantId)
                .query(JOB_MAPPER)
                .list();

        if (cancelled.isEmpty()) {
            return Optional.empty();
        }

        insertEvent(new JobEvent(
                null,
                jobId,
                JobEventType.CANCEL_REQUESTED.name(),
                JobStatus.RUNNING,
                JobStatus.RUNNING,
                now,
                jsonCodec.metadata(Map.of("reason", "Cooperative cancellation requested"))));
        return Optional.of(cancelled.get(0));
    }

    @Override
    @Transactional
    public Optional<Job> manualRetry(UUID jobId, String tenantId, Instant now, int additionalAttempts) {
        int extension = Math.max(1, additionalAttempts);
        List<Job> retried = jdbc.sql("""
                        UPDATE jobs
                        SET status = 'PENDING',
                            max_attempts = attempt_count + :extension,
                            next_execution_at = :now,
                            completed_at = NULL,
                            locked_by = NULL,
                            lease_expires_at = NULL,
                            cancel_requested_at = NULL,
                            last_error = NULL,
                            updated_at = :now,
                            version = version + 1
                        WHERE id = :jobId
                          AND tenant_id = :tenantId
                          AND status = 'DEAD'
                        RETURNING %s
                        """.formatted(JOB_COLUMNS))
                .param("extension", extension)
                .param("now", timestamp(now))
                .param("jobId", jobId)
                .param("tenantId", tenantId)
                .query(JOB_MAPPER)
                .list();

        if (retried.isEmpty()) {
            return Optional.empty();
        }

        insertEvent(new JobEvent(
                null,
                jobId,
                JobEventType.MANUAL_RETRY.name(),
                JobStatus.DEAD,
                JobStatus.PENDING,
                now,
                jsonCodec.metadata(Map.of("additionalAttempts", extension))));

        Job retriedJob = retried.get(0);
        outboxRepository.append(OutboxEvents.jobReady(
                retriedJob.id(), retriedJob.type().name(), retriedJob.tenantId(), now, now, "MANUAL_RETRY", jsonCodec));
        return Optional.of(retriedJob);
    }

    @Override
    public long countByStatus(JobStatus status) {
        return jdbc.sql("SELECT count(*) FROM jobs WHERE status = :status")
                .param("status", status.name())
                .query(Long.class)
                .single();
    }

    @Override
    public long countPendingByTenant(String tenantId) {
        return jdbc.sql("SELECT count(*) FROM jobs WHERE tenant_id = :tenantId AND status = 'PENDING'")
                .param("tenantId", tenantId)
                .query(Long.class)
                .single();
    }

    @Override
    public Optional<Instant> oldestPendingCreatedAt() {
        List<Instant> values = jdbc.sql("SELECT min(created_at) AS created_at FROM jobs WHERE status = 'PENDING'")
                .query((rs, rowNum) -> instant(rs, "created_at"))
                .list();
        if (values.isEmpty() || values.get(0) == null) {
            return Optional.empty();
        }
        return Optional.of(values.get(0));
    }

    @Override
    public List<JobAttempt> findAttempts(UUID jobId) {
        return jdbc.sql("""
                        SELECT id, job_id, attempt_number, worker_id, claim_generation, started_at,
                               finished_at, outcome, error_type, error_message, duration_ms
                        FROM job_attempts
                        WHERE job_id = :jobId
                        ORDER BY attempt_number ASC
                        """).param("jobId", jobId).query(ATTEMPT_MAPPER).list();
    }

    @Override
    public List<JobEvent> findEvents(UUID jobId) {
        return jdbc.sql("""
                        SELECT id, job_id, event_type, previous_state, new_state, occurred_at, metadata::text AS metadata
                        FROM job_events
                        WHERE job_id = :jobId
                        ORDER BY occurred_at ASC, id ASC
                        """).param("jobId", jobId).query(EVENT_MAPPER).list();
    }

    private void finalizeAttempt(JobCompletion completion) {
        jdbc.sql("""
                        UPDATE job_attempts
                        SET finished_at = :now,
                            outcome = :outcome,
                            error_type = :errorType,
                            error_message = :errorMessage,
                            duration_ms = :durationMs
                        WHERE id = :attemptId
                          AND job_id = :jobId
                          AND claim_generation = :claimGeneration
                          AND outcome IS NULL
                        """)
                .param("now", timestamp(completion.now()))
                .param("outcome", completion.attemptOutcome().name())
                .param("errorType", completion.errorType())
                .param("errorMessage", completion.errorMessage())
                .param("durationMs", completion.executionDuration().toMillis())
                .param("attemptId", completion.attemptId())
                .param("jobId", completion.jobId())
                .param("claimGeneration", completion.claimGeneration())
                .update();
    }

    private void markAttemptStaleInternal(UUID jobId, long claimGeneration, Instant now, String reason) {
        jdbc.sql("""
                        UPDATE job_attempts
                        SET finished_at = :now,
                            outcome = 'STALE',
                            error_type = 'STALE_CLAIM',
                            error_message = :reason
                        WHERE job_id = :jobId
                          AND claim_generation = :claimGeneration
                          AND outcome IS NULL
                        """)
                .param("now", timestamp(now))
                .param("reason", reason)
                .param("jobId", jobId)
                .param("claimGeneration", claimGeneration)
                .update();
    }

    private void insertEvent(JobEvent event) {
        jdbc.sql("""
                        INSERT INTO job_events (
                            job_id, event_type, previous_state, new_state, occurred_at, metadata
                        ) VALUES (
                            :jobId, :eventType, :previousState, :newState, :occurredAt,
                            CAST(:metadata AS jsonb)
                        )
                        """)
                .param("jobId", event.jobId())
                .param("eventType", event.eventType())
                .param(
                        "previousState",
                        event.previousState() == null
                                ? null
                                : event.previousState().name())
                .param(
                        "newState",
                        event.newState() == null ? null : event.newState().name())
                .param("occurredAt", timestamp(event.occurredAt()))
                .param("metadata", event.metadata())
                .update();
    }

    private static Job mapJob(ResultSet rs, int rowNum) throws SQLException {
        return new Job(
                rs.getObject("id", UUID.class),
                rs.getString("tenant_id"),
                JobType.valueOf(rs.getString("job_type")),
                rs.getString("payload"),
                rs.getInt("payload_schema_version"),
                rs.getString("payload_hash"),
                JobStatus.valueOf(rs.getString("status")),
                rs.getInt("priority"),
                rs.getInt("attempt_count"),
                rs.getInt("max_attempts"),
                instant(rs, "next_execution_at"),
                instant(rs, "created_at"),
                instant(rs, "updated_at"),
                instant(rs, "started_at"),
                instant(rs, "completed_at"),
                rs.getString("locked_by"),
                instant(rs, "lease_expires_at"),
                rs.getLong("claim_generation"),
                rs.getString("idempotency_key"),
                instant(rs, "cancel_requested_at"),
                rs.getString("last_error"),
                rs.getLong("version"));
    }

    private static JobAttempt mapAttempt(ResultSet rs, int rowNum) throws SQLException {
        String outcome = rs.getString("outcome");
        Long duration = rs.getObject("duration_ms", Long.class);
        return new JobAttempt(
                rs.getObject("id", UUID.class),
                rs.getObject("job_id", UUID.class),
                rs.getInt("attempt_number"),
                rs.getString("worker_id"),
                rs.getLong("claim_generation"),
                instant(rs, "started_at"),
                instant(rs, "finished_at"),
                outcome == null ? null : AttemptOutcome.valueOf(outcome),
                rs.getString("error_type"),
                rs.getString("error_message"),
                duration);
    }

    private static JobEvent mapEvent(ResultSet rs, int rowNum) throws SQLException {
        String previous = rs.getString("previous_state");
        String next = rs.getString("new_state");
        return new JobEvent(
                rs.getLong("id"),
                rs.getObject("job_id", UUID.class),
                rs.getString("event_type"),
                previous == null ? null : JobStatus.valueOf(previous),
                next == null ? null : JobStatus.valueOf(next),
                instant(rs, "occurred_at"),
                rs.getString("metadata"));
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
