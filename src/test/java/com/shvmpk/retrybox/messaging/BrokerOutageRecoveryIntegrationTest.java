package com.shvmpk.retrybox.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobService;
import com.shvmpk.retrybox.job.application.JobSubmissionCommand;
import com.shvmpk.retrybox.job.application.JobSubmissionResult;
import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.RabbitTestSupport;
import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Exercises the boundary between a committed outbox row and an unavailable broker. The broker
 * process is stopped and restarted with its container and port mapping intact, so running client
 * contexts must recover their connections rather than reconnect to new addresses.
 */
@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=true",
            "retrybox.messaging.enabled=true",
            "retrybox.worker.concurrency=2",
            "retrybox.worker.queue-capacity=2",
            "retrybox.worker.lease-duration=3s",
            "retrybox.worker.heartbeat-interval=500ms",
            "retrybox.worker.max-execution-time=30s",
            "retrybox.worker.shutdown-grace=3s",
            "retrybox.recovery.sweep-interval=200ms",
            "retrybox.recovery.retry-sweep-interval=100ms",
            "retrybox.messaging.outbox-poll-interval=100ms",
            "retrybox.messaging.publisher-batch-size=10",
            "retrybox.messaging.publisher-lease=10s",
            "retrybox.messaging.publish-confirm-timeout=2s",
            "retrybox.messaging.publish-initial-backoff=100ms",
            "retrybox.messaging.publish-max-backoff=1s",
            "retrybox.messaging.consumer-prefetch=2",
            "retrybox.messaging.consumer-retry-delay=500ms",
            "retrybox.messaging.consumer-max-retries=4"
        })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class BrokerOutageRecoveryIntegrationTest extends RabbitTestSupport {

    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(30);

    @Autowired
    private JobService jobService;

    @Autowired
    private JobRepository repository;

    @Autowired
    private JdbcClient jdbcClient;

    @Test
    void preservesCommittedOutboxUntilBrokerReturnsAndThenCompletesTheJob() throws Exception {
        JobSubmissionResult result;
        try {
            stopBroker();

            result = jobService.submit(new JobSubmissionCommand(
                    JobFixtures.TENANT,
                    JobType.EMAIL_NOTIFICATION,
                    "{\"recipient\":\"user@example.com\",\"subject\":\"Broker outage\"}",
                    null,
                    null,
                    null,
                    null,
                    "broker-outage"));

            UUID jobId = result.job().id();
            await("outbox records the committed submission", () -> pendingOutboxEvents(jobId) == 1);

            // Stay down long enough for the publisher to attempt, fail, and back off.
            Thread.sleep(1500);

            Job waiting = repository.findById(jobId).orElseThrow();
            assertThat(waiting.status()).isEqualTo(JobStatus.PENDING);
            assertThat(waiting.attemptCount()).isZero();
            assertThat(pendingOutboxEvents(jobId)).isEqualTo(1);
            assertThat(repository.findAttempts(jobId)).isEmpty();
        } finally {
            startBroker();
        }

        UUID jobId = result.job().id();
        await("outbox event is published after the broker returns", () -> pendingOutboxEvents(jobId) == 0);
        Job completed = awaitJob(jobId, JobStatus.COMPLETED);

        assertThat(completed.attemptCount()).isEqualTo(1);
        assertThat(repository.findAttempts(jobId))
                .singleElement()
                .satisfies(attempt -> assertThat(attempt.outcome()).isEqualTo(AttemptOutcome.SUCCEEDED));
    }

    private long pendingOutboxEvents(UUID jobId) {
        return jdbcClient
                .sql("SELECT count(*) FROM outbox_events WHERE aggregate_id = :jobId AND published_at IS NULL")
                .param("jobId", jobId)
                .query(Long.class)
                .single();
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
