package com.shvmpk.retrybox.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.shvmpk.retrybox.RetryBoxApplication;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobService;
import com.shvmpk.retrybox.job.application.JobSubmissionCommand;
import com.shvmpk.retrybox.job.application.JobSubmissionResult;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobEventType;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Starts a fresh application process after accepted work was committed, then starts a second
 * process after accepting more work. Every accepted job must execute exactly once, proving that
 * PostgreSQL, not process memory, owns the pending queue across restarts.
 */
@SpringBootTest(properties = {"retrybox.worker.enabled=false", "retrybox.messaging.enabled=false"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ProcessRestartIntegrationTest extends PostgresTestSupport {

    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(30);

    @Autowired
    private JobService jobService;

    @Autowired
    private JobRepository repository;

    @Test
    void acceptedJobsExecuteOnceAcrossIndependentApplicationStarts() throws Exception {
        UUID firstJob = submit("process-restart-first", "report-first");
        assertThat(repository.findById(firstJob).orElseThrow().status()).isEqualTo(JobStatus.PENDING);

        try (ConfigurableApplicationContext firstProcess = startWorkerProcess()) {
            assertThat(firstProcess.isActive()).isTrue();
            awaitJob(firstJob, JobStatus.COMPLETED);
        }

        UUID secondJob = submit("process-restart-second", "report-second");
        assertThat(repository.findById(secondJob).orElseThrow().status()).isEqualTo(JobStatus.PENDING);

        try (ConfigurableApplicationContext secondProcess = startWorkerProcess()) {
            assertThat(secondProcess.isActive()).isTrue();
            awaitJob(secondJob, JobStatus.COMPLETED);
        }

        assertThat(repository.findAttempts(firstJob)).hasSize(1);
        assertThat(repository.findAttempts(secondJob)).hasSize(1);
        assertThat(repository.findEvents(firstJob))
                .extracting(event -> event.eventType())
                .containsExactly(
                        JobEventType.SUBMITTED.name(), JobEventType.CLAIMED.name(), JobEventType.COMPLETED.name());
        assertThat(repository.findEvents(secondJob))
                .extracting(event -> event.eventType())
                .containsExactly(
                        JobEventType.SUBMITTED.name(), JobEventType.CLAIMED.name(), JobEventType.COMPLETED.name());
    }

    private UUID submit(String idempotencyKey, String reportId) {
        JobSubmissionResult result = jobService.submit(new JobSubmissionCommand(
                JobFixtures.TENANT,
                JobType.REPORT_GENERATION,
                "{\"reportId\":\"%s\",\"format\":\"PDF\"}".formatted(reportId),
                null,
                null,
                null,
                null,
                idempotencyKey));
        return result.job().id();
    }

    private ConfigurableApplicationContext startWorkerProcess() {
        List<String> arguments = new ArrayList<>();
        arguments.add("--spring.main.banner-mode=off");
        arguments.add("--spring.flyway.enabled=false");
        arguments.add("--spring.datasource.url=" + POSTGRES.getJdbcUrl());
        arguments.add("--spring.datasource.username=" + POSTGRES.getUsername());
        arguments.add("--spring.datasource.password=" + POSTGRES.getPassword());
        arguments.add("--spring.datasource.hikari.maximum-pool-size=4");
        arguments.add("--retrybox.worker.enabled=true");
        arguments.add("--retrybox.worker.concurrency=2");
        arguments.add("--retrybox.worker.queue-capacity=2");
        arguments.add("--retrybox.worker.poll-interval=100ms");
        arguments.add("--retrybox.worker.lease-duration=3s");
        arguments.add("--retrybox.worker.heartbeat-interval=500ms");
        arguments.add("--retrybox.worker.max-execution-time=30s");
        arguments.add("--retrybox.worker.shutdown-grace=2s");
        arguments.add("--retrybox.recovery.sweep-interval=200ms");
        arguments.add("--retrybox.recovery.retry-sweep-interval=100ms");
        arguments.add("--retrybox.messaging.enabled=false");

        return new SpringApplicationBuilder(RetryBoxApplication.class)
                .web(WebApplicationType.NONE)
                .run(arguments.toArray(String[]::new));
    }

    private Job awaitJob(UUID jobId, JobStatus status) {
        await(
                "job " + jobId + " reaches " + status,
                () -> repository
                        .findById(jobId)
                        .map(job -> job.status() == status)
                        .orElse(false));
        return repository.findById(jobId).orElseThrow();
    }

    private static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + AWAIT_TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                fail("Interrupted while waiting for " + description);
            }
        }
        fail("Timed out waiting for " + description);
    }
}
