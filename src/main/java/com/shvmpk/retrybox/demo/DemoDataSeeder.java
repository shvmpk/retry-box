package com.shvmpk.retrybox.demo;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.job.JobPage;
import com.shvmpk.retrybox.job.application.IdempotencyConflictException;
import com.shvmpk.retrybox.job.application.JobService;
import com.shvmpk.retrybox.job.application.JobSubmissionCommand;
import com.shvmpk.retrybox.job.application.JobSubmissionResult;
import com.shvmpk.retrybox.job.domain.InvalidJobStateException;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Seeds a realistic demo scenario set through the real {@link JobService} submission path.
 *
 * <p>Every scenario uses a deterministic idempotency key and stable submission fields, so restarts
 * and multiple runtime instances replay the existing records instead of creating duplicates. No
 * database rows are inserted directly; each job writes its outbox event and is processed by the
 * normal broker and worker path.
 */
@Component
@ConditionalOnProperty(prefix = "retrybox.demo", name = "enabled", havingValue = "true")
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);
    private static final int DEFAULT_PRIORITY = 100;

    static final List<DemoScenario> SCENARIOS = List.of(
            new DemoScenario(
                    "demo-email-order-ready",
                    JobType.EMAIL_NOTIFICATION,
                    "{\"recipient\":\"customer@example.com\",\"subject\":\"Your order is ready\","
                            + "\"template\":\"order-ready\",\"demo\":{\"durationMs\":300}}",
                    null,
                    null,
                    false),
            new DemoScenario(
                    "demo-report-monthly-inventory",
                    JobType.REPORT_GENERATION,
                    "{\"reportId\":\"monthly-inventory-2026-12\",\"format\":\"PDF\","
                            + "\"demo\":{\"durationMs\":600}}",
                    null,
                    null,
                    false),
            new DemoScenario(
                    "demo-file-invoice-index",
                    JobType.FILE_PROCESSING,
                    "{\"fileId\":\"invoice-batch-0142.pdf\",\"operation\":\"INDEX\","
                            + "\"demo\":{\"durationMs\":200}}",
                    null,
                    null,
                    false),
            new DemoScenario(
                    "demo-file-transcription-long-running",
                    JobType.FILE_PROCESSING,
                    "{\"fileId\":\"customer-discovery-raw.wav\",\"operation\":\"TRANSCRIBE\","
                            + "\"demo\":{\"durationMs\":420000}}",
                    null,
                    null,
                    false),
            new DemoScenario(
                    "demo-report-retry-wait",
                    JobType.REPORT_GENERATION,
                    "{\"reportId\":\"quarterly-revenue-2026-Q4\",\"format\":\"CSV\","
                            + "\"demo\":{\"failFirstAttempts\":1,\"durationMs\":250}}",
                    null,
                    null,
                    false),
            new DemoScenario(
                    "demo-file-dead-scan",
                    JobType.FILE_PROCESSING,
                    "{\"fileId\":\"archive-corrupt.zip\",\"operation\":\"SCAN\","
                            + "\"demo\":{\"failFirstAttempts\":1}}",
                    1,
                    null,
                    false),
            new DemoScenario(
                    "demo-email-future-digest",
                    JobType.EMAIL_NOTIFICATION,
                    "{\"recipient\":\"digest@example.com\",\"subject\":\"Weekly operations digest\","
                            + "\"template\":\"weekly-digest\"}",
                    null,
                    Duration.ofDays(7),
                    false),
            new DemoScenario(
                    "demo-report-future-compliance",
                    JobType.REPORT_GENERATION,
                    "{\"reportId\":\"annual-compliance-2026\",\"format\":\"CSV\"}",
                    null,
                    Duration.ofDays(30),
                    false),
            new DemoScenario(
                    "demo-email-cancelled-campaign",
                    JobType.EMAIL_NOTIFICATION,
                    "{\"recipient\":\"campaign@example.com\",\"subject\":\"Cancelled campaign\","
                            + "\"template\":\"promotion\",\"demo\":{\"durationMs\":60000}}",
                    null,
                    null,
                    true));

    private final JobService jobService;
    private final RetryBoxProperties properties;
    private final Clock clock;

    public DemoDataSeeder(JobService jobService, RetryBoxProperties properties, Clock clock) {
        this.jobService = jobService;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        seed();
    }

    public SeedSummary seed() {
        String tenant = properties.demo().tenant();
        int created = 0;
        int replayed = 0;
        int cancellations = 0;

        Map<String, Job> existingByKey = existingJobsByKey(tenant);
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);

        for (DemoScenario scenario : SCENARIOS) {
            Instant scheduledAt = resolveScheduledAt(scenario, existingByKey, now);
            JobSubmissionCommand command = new JobSubmissionCommand(
                    tenant,
                    scenario.type(),
                    scenario.payload(),
                    null,
                    DEFAULT_PRIORITY,
                    scenario.maxAttempts(),
                    scheduledAt,
                    scenario.idempotencyKey());
            JobSubmissionResult result = submit(tenant, scenario, command);

            if (result.replay()) {
                replayed++;
                log.info(
                        "Demo scenario {} replayed existing job {}",
                        scenario.idempotencyKey(),
                        result.job().id());
            } else {
                created++;
            }
            if (scenario.cancelAfterSubmit() && cancelIfNeeded(tenant, result.job())) {
                cancellations++;
            }
        }

        log.info(
                "Demo data ready for tenant {}: created={}, replayed={}, cancellationsApplied={}",
                tenant,
                created,
                replayed,
                cancellations);
        return new SeedSummary(tenant, created, replayed, cancellations, SCENARIOS.size());
    }

    private JobSubmissionResult submit(String tenant, DemoScenario scenario, JobSubmissionCommand command) {
        try {
            return jobService.submit(command);
        } catch (IdempotencyConflictException exception) {
            if (scenario.scheduledOffset() == null) {
                throw exception;
            }
            // Another instance seeded the scheduled scenario with a slightly different base time
            // during a concurrent first start. The existing job is the canonical seed row.
            Job existing = existingJobsByKey(tenant, Set.of(scenario.idempotencyKey()))
                    .get(scenario.idempotencyKey());
            if (existing == null) {
                throw exception;
            }
            return new JobSubmissionResult(existing, true);
        }
    }

    private static Instant resolveScheduledAt(
            DemoScenario scenario, Map<String, Job> existingByKey, Instant now) {
        if (scenario.scheduledOffset() == null) {
            return null;
        }
        Job existing = existingByKey.get(scenario.idempotencyKey());
        if (existing != null) {
            return existing.nextExecutionAt();
        }
        return now.plus(scenario.scheduledOffset());
    }

    private Map<String, Job> existingJobsByKey(String tenant) {
        Set<String> keys = new HashSet<>();
        for (DemoScenario scenario : SCENARIOS) {
            keys.add(scenario.idempotencyKey());
        }
        return existingJobsByKey(tenant, keys);
    }

    private Map<String, Job> existingJobsByKey(String tenant, Set<String> keys) {
        Map<String, Job> existing = new HashMap<>();
        int pageSize = Math.min(100, properties.admission().maxPageSize());
        for (int page = 0; existing.size() < keys.size(); page++) {
            JobPage jobPage = jobService.list(tenant, null, null, page, pageSize);
            if (jobPage.items().isEmpty()) {
                break;
            }
            for (Job job : jobPage.items()) {
                if (job.idempotencyKey() != null && keys.contains(job.idempotencyKey())) {
                    existing.putIfAbsent(job.idempotencyKey(), job);
                }
            }
            if ((page + 1L) * pageSize >= jobPage.totalElements()) {
                break;
            }
        }
        return existing;
    }

    private boolean cancelIfNeeded(String tenant, Job job) {
        if (job.status() == JobStatus.CANCELLED) {
            return false;
        }
        try {
            jobService.cancel(tenant, job.id());
            return true;
        } catch (InvalidJobStateException exception) {
            Job current = jobService.get(tenant, job.id());
            if (current.status() == JobStatus.CANCELLED) {
                return false;
            }
            log.warn(
                    "Demo scenario {} could not be cancelled because it is already {}",
                    job.idempotencyKey(),
                    current.status());
            return false;
        }
    }

    public record SeedSummary(
            String tenant, int created, int replayed, int cancellationsApplied, int totalScenarios) {}

    record DemoScenario(
            String idempotencyKey,
            JobType type,
            String payload,
            Integer maxAttempts,
            Duration scheduledOffset,
            boolean cancelAfterSubmit) {}
}
