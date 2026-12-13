package com.shvmpk.retrybox.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.shvmpk.retrybox.RetryBoxApplication;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobService;
import com.shvmpk.retrybox.job.application.JobSubmissionCommand;
import com.shvmpk.retrybox.job.application.JobSubmissionResult;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.RabbitTestSupport;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;

@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=false",
            "retrybox.messaging.enabled=true",
            "retrybox.messaging.outbox-poll-interval=100ms",
            "retrybox.messaging.consumer-prefetch=4",
            "retrybox.messaging.consumer-retry-delay=500ms",
            "retrybox.messaging.consumer-max-retries=4",
            "retrybox.messaging.publish-confirm-timeout=2s"
        })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class MultiWorkerMessagingIntegrationTest extends RabbitTestSupport {

    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(30);

    @Autowired
    private JobService jobService;

    @Autowired
    private JobRepository repository;

    @Autowired
    private JdbcClient jdbcClient;

    private final List<ConfigurableApplicationContext> workers = new ArrayList<>();

    @BeforeEach
    void startIndependentWorkers() {
        workers.add(startWorker());
        workers.add(startWorker());
    }

    @AfterEach
    void stopIndependentWorkers() {
        for (int index = workers.size() - 1; index >= 0; index--) {
            workers.get(index).close();
        }
        workers.clear();
    }

    @Test
    void twoIndependentWorkerProcessesCompleteEveryJobExactlyOnceAcrossConsumers() {
        int jobCount = 16;
        List<UUID> jobIds = new ArrayList<>();
        for (int index = 0; index < jobCount; index++) {
            JobSubmissionResult result = jobService.submit(new JobSubmissionCommand(
                    JobFixtures.TENANT,
                    JobType.REPORT_GENERATION,
                    "{\"reportId\":\"multi-%d\",\"format\":\"PDF\"}".formatted(index),
                    null,
                    null,
                    null,
                    null,
                    "multi-worker-" + index + "-" + UUID.randomUUID()));
            jobIds.add(result.job().id());
        }

        for (UUID jobId : jobIds) {
            Job completed = awaitJob(jobId, JobStatus.COMPLETED);
            assertThat(completed.attemptCount()).isEqualTo(1);
            assertThat(repository.findAttempts(jobId)).hasSize(1);
        }

        Long distinctWorkers = jdbcClient
                .sql("SELECT count(DISTINCT worker_id) FROM job_attempts")
                .query(Long.class)
                .single();
        assertThat(distinctWorkers).isGreaterThanOrEqualTo(2);
        assertThat(jdbcClient
                        .sql("SELECT count(*) FROM job_attempts WHERE outcome IS NULL")
                        .query(Long.class)
                        .single())
                .isZero();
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

    private ConfigurableApplicationContext startWorker() {
        // Command-line arguments are used instead of default properties so the container
        // connection details take precedence over the local values in application.yml.
        List<String> arguments = new ArrayList<>();
        arguments.add("--spring.main.banner-mode=off");
        arguments.add("--spring.flyway.enabled=false");
        arguments.add("--spring.datasource.url=" + POSTGRES.getJdbcUrl());
        arguments.add("--spring.datasource.username=" + POSTGRES.getUsername());
        arguments.add("--spring.datasource.password=" + POSTGRES.getPassword());
        arguments.add("--spring.datasource.hikari.maximum-pool-size=4");
        arguments.add("--spring.amqp.rabbitmq.host=" + RABBIT.getHost());
        arguments.add("--spring.amqp.rabbitmq.port=" + amqpPort());
        arguments.add("--spring.amqp.rabbitmq.username=" + RABBIT.getAdminUsername());
        arguments.add("--spring.amqp.rabbitmq.password=" + RABBIT.getAdminPassword());
        arguments.add("--retrybox.worker.enabled=true");
        arguments.add("--retrybox.worker.concurrency=1");
        arguments.add("--retrybox.worker.queue-capacity=1");
        arguments.add("--retrybox.worker.lease-duration=5s");
        arguments.add("--retrybox.worker.heartbeat-interval=1s");
        arguments.add("--retrybox.worker.max-execution-time=30s");
        arguments.add("--retrybox.worker.shutdown-grace=3s");
        arguments.add("--retrybox.recovery.sweep-interval=500ms");
        arguments.add("--retrybox.recovery.retry-sweep-interval=200ms");
        arguments.add("--retrybox.messaging.enabled=true");
        arguments.add("--retrybox.messaging.outbox-poll-interval=50ms");
        arguments.add("--retrybox.messaging.consumer-prefetch=1");
        arguments.add("--retrybox.messaging.consumer-retry-delay=500ms");
        arguments.add("--retrybox.messaging.consumer-max-retries=4");
        arguments.add("--retrybox.messaging.publish-confirm-timeout=2s");
        arguments.add("--retrybox.messaging.publisher-lease=10s");

        return new SpringApplicationBuilder(RetryBoxApplication.class)
                .web(WebApplicationType.NONE)
                .run(arguments.toArray(String[]::new));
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
