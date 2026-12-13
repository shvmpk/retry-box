package com.shvmpk.retrybox.job.application;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.job.DuplicateIdempotencyKeyException;
import com.shvmpk.retrybox.job.JobFilter;
import com.shvmpk.retrybox.job.JobPage;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.domain.InvalidJobStateException;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobAttempt;
import com.shvmpk.retrybox.job.domain.JobEvent;
import com.shvmpk.retrybox.job.domain.JobEventType;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.platform.JsonCodec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
public class JobService {

    private static final int SUPPORTED_PAYLOAD_SCHEMA_VERSION = 1;

    private final JobRepository repository;
    private final RetryBoxProperties properties;
    private final JsonCodec jsonCodec;
    private final JobMetrics metrics;
    private final Clock clock;

    public JobService(
            JobRepository repository,
            RetryBoxProperties properties,
            JsonCodec jsonCodec,
            JobMetrics metrics,
            Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.jsonCodec = jsonCodec;
        this.metrics = metrics;
        this.clock = clock;
    }

    public JobSubmissionResult submit(JobSubmissionCommand command) {
        String tenantId = requireTenant(command.tenantId());
        if (command.type() == null) {
            throw new IllegalArgumentException("Job type is required");
        }
        if (command.payload() == null || command.payload().isBlank()) {
            throw new IllegalArgumentException("Job payload is required");
        }

        JsonNode payloadNode = jsonCodec.readTree(command.payload());
        String canonicalPayload = jsonCodec.canonicalJson(payloadNode);
        int payloadBytes = canonicalPayload.getBytes(StandardCharsets.UTF_8).length;
        if (payloadBytes > properties.admission().maxPayloadBytes()) {
            throw new IllegalArgumentException("Job payload exceeds the maximum of "
                    + properties.admission().maxPayloadBytes() + " bytes");
        }

        int payloadSchemaVersion = command.payloadSchemaVersion() == null
                ? SUPPORTED_PAYLOAD_SCHEMA_VERSION
                : command.payloadSchemaVersion();
        if (payloadSchemaVersion != SUPPORTED_PAYLOAD_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported payload schema version " + payloadSchemaVersion
                    + "; this deployment supports version " + SUPPORTED_PAYLOAD_SCHEMA_VERSION);
        }

        int priority = command.priority() == null ? 100 : command.priority();
        if (priority < 0 || priority > 1000) {
            throw new IllegalArgumentException("Priority must be between 0 and 1000");
        }

        int maxAttempts = command.maxAttempts() == null
                ? properties.retry().policyFor(command.type().policyKey()).defaultMaxAttempts()
                : command.maxAttempts();
        if (maxAttempts < 1 || maxAttempts > properties.retry().maxAllowedAttempts()) {
            throw new IllegalArgumentException(
                    "Max attempts must be between 1 and " + properties.retry().maxAllowedAttempts());
        }

        String idempotencyKey = normalizeIdempotencyKey(command.idempotencyKey());
        Instant now = clock.instant();
        Instant nextExecutionAt =
                command.scheduledAt() == null || !command.scheduledAt().isAfter(now) ? now : command.scheduledAt();

        String payloadHash = jsonCodec.requestHash(
                tenantId,
                command.type().name(),
                canonicalPayload,
                payloadSchemaVersion,
                priority,
                maxAttempts,
                command.scheduledAt());

        if (idempotencyKey != null) {
            var existing = repository.findByTenantAndIdempotencyKey(tenantId, idempotencyKey);
            if (existing.isPresent()) {
                return replayOrConflict(existing.get(), payloadHash, tenantId, idempotencyKey);
            }
        }

        long pendingForTenant = repository.countPendingByTenant(tenantId);
        if (pendingForTenant >= properties.admission().maxPendingPerTenant()) {
            metrics.submissionRejected();
            throw new AdmissionLimitExceededException(
                    tenantId, pendingForTenant, properties.admission().maxPendingPerTenant());
        }

        Job job = new Job(
                UUID.randomUUID(),
                tenantId,
                command.type(),
                canonicalPayload,
                payloadSchemaVersion,
                payloadHash,
                JobStatus.PENDING,
                priority,
                0,
                maxAttempts,
                nextExecutionAt,
                now,
                now,
                null,
                null,
                null,
                null,
                0L,
                idempotencyKey,
                null,
                null,
                0L);

        JobEvent event = new JobEvent(
                null,
                job.id(),
                JobEventType.SUBMITTED.name(),
                null,
                JobStatus.PENDING,
                now,
                jsonCodec.metadata(Map.of(
                        "jobType",
                        command.type().name(),
                        "priority",
                        priority,
                        "maxAttempts",
                        maxAttempts,
                        "payloadSchemaVersion",
                        payloadSchemaVersion)));

        try {
            Job inserted = repository.insert(job, event);
            metrics.jobSubmitted(inserted.type());
            return new JobSubmissionResult(inserted, false);
        } catch (DuplicateIdempotencyKeyException exception) {
            if (idempotencyKey == null) {
                throw exception;
            }
            Job existing = repository
                    .findByTenantAndIdempotencyKey(tenantId, idempotencyKey)
                    .orElseThrow(() -> exception);
            return replayOrConflict(existing, payloadHash, tenantId, idempotencyKey);
        }
    }

    @Transactional(readOnly = true)
    public Job get(String tenantId, UUID jobId) {
        return repository
                .findByIdAndTenant(jobId, requireTenant(tenantId))
                .orElseThrow(() -> new JobNotFoundException(jobId));
    }

    @Transactional(readOnly = true)
    public JobPage list(String tenantId, JobStatus status, JobType type, int page, int size) {
        if (page < 0) {
            throw new IllegalArgumentException("Page must be zero or greater");
        }
        int maxPageSize = properties.admission().maxPageSize();
        if (size < 1 || size > maxPageSize) {
            throw new IllegalArgumentException("Page size must be between 1 and " + maxPageSize);
        }
        return repository.findPage(new JobFilter(requireTenant(tenantId), status, type, page, size));
    }

    public Job cancel(String tenantId, UUID jobId) {
        String tenant = requireTenant(tenantId);
        Instant now = clock.instant();
        Job job = get(tenant, jobId);

        return switch (job.status()) {
            case PENDING, RETRY_WAIT ->
                repository
                        .cancelPendingOrRetryWait(jobId, tenant, now)
                        .orElseGet(() -> reloadAfterLostTransition(tenant, jobId));
            case RUNNING -> {
                if (job.isCancellationRequested()) {
                    yield job;
                }
                yield repository
                        .requestCancellation(jobId, tenant, now)
                        .orElseGet(() -> reloadForCancellation(tenant, jobId));
            }
            case COMPLETED, CANCELLED, DEAD ->
                throw new InvalidJobStateException("Job " + jobId + " is already " + job.status());
        };
    }

    public Job retry(String tenantId, UUID jobId) {
        String tenant = requireTenant(tenantId);
        Job job = get(tenant, jobId);
        if (job.status() != JobStatus.DEAD) {
            throw new InvalidJobStateException(
                    "Only DEAD jobs can be retried manually; current status is " + job.status());
        }
        return repository
                .manualRetry(jobId, tenant, clock.instant(), properties.retry().manualRetryBudget())
                .orElseGet(() -> reloadAfterLostTransition(tenant, jobId));
    }

    @Transactional(readOnly = true)
    public List<JobAttempt> attempts(String tenantId, UUID jobId) {
        get(tenantId, jobId);
        return repository.findAttempts(jobId);
    }

    @Transactional(readOnly = true)
    public List<JobEvent> events(String tenantId, UUID jobId) {
        get(tenantId, jobId);
        return repository.findEvents(jobId);
    }

    private JobSubmissionResult replayOrConflict(
            Job existing, String payloadHash, String tenantId, String idempotencyKey) {
        if (!existing.payloadHash().equals(payloadHash)) {
            metrics.idempotencyConflict();
            throw new IdempotencyConflictException(tenantId, idempotencyKey);
        }
        metrics.idempotentReplay();
        return new JobSubmissionResult(existing, true);
    }

    private Job reloadAfterLostTransition(String tenantId, UUID jobId) {
        Job current = get(tenantId, jobId);
        throw new InvalidJobStateException(
                "Job " + jobId + " changed state to " + current.status() + " while the request was being processed");
    }

    private Job reloadForCancellation(String tenantId, UUID jobId) {
        Job current = get(tenantId, jobId);
        if (current.status() == JobStatus.RUNNING && current.isCancellationRequested()) {
            return current;
        }
        throw new InvalidJobStateException("Job " + jobId + " changed state to " + current.status()
                + " while the cancellation request was being processed");
    }

    private static String requireTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("Tenant id is required");
        }
        String normalized = tenantId.trim();
        if (!normalized.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("Tenant id must contain only letters, digits, hyphens, and underscores");
        }
        return normalized;
    }

    private static String normalizeIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        String normalized = idempotencyKey.trim();
        if (normalized.length() > 128) {
            throw new IllegalArgumentException("Idempotency-Key must be at most 128 characters");
        }
        return normalized;
    }
}
