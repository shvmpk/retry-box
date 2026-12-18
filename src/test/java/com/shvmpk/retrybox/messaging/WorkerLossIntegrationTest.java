package com.shvmpk.retrybox.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.shvmpk.retrybox.RetryBoxApplication;
import com.shvmpk.retrybox.execution.JobExecutionContext;
import com.shvmpk.retrybox.execution.JobHandler;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobService;
import com.shvmpk.retrybox.job.application.JobSubmissionCommand;
import com.shvmpk.retrybox.job.application.JobSubmissionResult;
import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobAttempt;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.RabbitTestSupport;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Stops a worker while a handler is still executing and proves that a second worker takes over
 * through lease recovery, rejects the late result with claim-generation fencing, and records one
 * abandoned attempt plus one successful attempt. The stopped worker is then restarted to prove it
 * rejoins without replaying the completed job.
 */
@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=false",
            "retrybox.messaging.enabled=true",
            "retrybox.messaging.outbox-poll-interval=100ms",
            "retrybox.messaging.consumer-retry-delay=500ms",
            "retrybox.messaging.consumer-max-retries=4",
            "retrybox.messaging.publish-confirm-timeout=2s"
        })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class WorkerLossIntegrationTest extends RabbitTestSupport {

    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(40);

    @Autowired
    private JobService jobService;

    @Autowired
    private JobRepository repository;

    private final List<ConfigurableApplicationContext> workers = new ArrayList<>();

    @AfterEach
    void stopWorkers() {
        for (int index = workers.size() - 1; index >= 0; index--) {
            ConfigurableApplicationContext worker = workers.get(index);
            if (worker.isActive()) {
                worker.close();
            }
        }
        workers.clear();
    }

    @Test
    void secondWorkerRecoversStoppedWorkersJobAndRestartedWorkerDoesNotReplayIt() throws Exception {
        BlockingEmailHandler.reset();
        ConfigurableApplicationContext firstWorker = startWorker(true);
        workers.add(firstWorker);

        JobSubmissionResult result = jobService.submit(new JobSubmissionCommand(
                JobFixtures.TENANT,
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"user@example.com\",\"subject\":\"Worker loss\"}",
                null,
                null,
                null,
                null,
                "worker-loss"));
        UUID jobId = result.job().id();

        await("blocking handler starts", WorkerLossIntegrationTest::handlerStarted);
        Job running = awaitJob(jobId, JobStatus.RUNNING);
        assertThat(running.lockedBy()).isNotNull();
        String stoppedWorkerId = running.lockedBy();

        ConfigurableApplicationContext secondWorker = startWorker(false);
        workers.add(secondWorker);

        // The listener container cannot finish the in-flight delivery, but the lifecycle timeout
        // lets the context stop without waiting forever for a handler that ignores interruption.
        firstWorker.close();
        workers.remove(firstWorker);

        Job completed = awaitJob(jobId, JobStatus.COMPLETED);
        assertThat(completed.attemptCount()).isEqualTo(2);
        assertThat(completed.lockedBy()).isNull();

        List<JobAttempt> attempts = repository.findAttempts(jobId);
        assertThat(attempts).hasSize(2);
        assertThat(attempts.get(0).outcome()).isEqualTo(AttemptOutcome.ABANDONED);
        assertThat(attempts.get(0).workerId()).isEqualTo(stoppedWorkerId);
        assertThat(attempts.get(1).outcome()).isEqualTo(AttemptOutcome.SUCCEEDED);
        assertThat(attempts.get(1).workerId()).isNotEqualTo(stoppedWorkerId);
        assertThat(repository.findEvents(jobId))
                .extracting(event -> event.eventType())
                .contains("LEASE_EXPIRED");

        BlockingEmailHandler.release();
        Thread.sleep(750);
        assertThat(repository.findAttempts(jobId)).hasSize(2);
        assertThat(repository.findById(jobId).orElseThrow().status()).isEqualTo(JobStatus.COMPLETED);

        ConfigurableApplicationContext restartedWorker = startWorker(false);
        workers.add(restartedWorker);

        JobSubmissionResult next = jobService.submit(new JobSubmissionCommand(
                JobFixtures.TENANT,
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"user@example.com\",\"subject\":\"After restart\"}",
                null,
                null,
                null,
                null,
                "worker-restart"));
        Job nextCompleted = awaitJob(next.job().id(), JobStatus.COMPLETED);
        assertThat(nextCompleted.attemptCount()).isEqualTo(1);
        assertThat(repository.findAttempts(next.job().id())).hasSize(1);

        Thread.sleep(750);
        assertThat(repository.findById(jobId).orElseThrow().status()).isEqualTo(JobStatus.COMPLETED);
        assertThat(repository.findAttempts(jobId)).hasSize(2);
    }

    private ConfigurableApplicationContext startWorker(boolean blockingHandler) {
        List<String> arguments = new ArrayList<>();
        arguments.add("--spring.main.banner-mode=off");
        arguments.add("--spring.main.web-application-type=none");
        arguments.add("--spring.flyway.enabled=false");
        arguments.add("--spring.lifecycle.timeout-per-shutdown-phase=2s");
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
        arguments.add("--retrybox.worker.lease-duration=3s");
        arguments.add("--retrybox.worker.heartbeat-interval=500ms");
        arguments.add("--retrybox.worker.max-execution-time=30s");
        arguments.add("--retrybox.worker.shutdown-grace=1s");
        arguments.add("--retrybox.recovery.sweep-interval=200ms");
        arguments.add("--retrybox.recovery.retry-sweep-interval=100ms");
        arguments.add("--retrybox.messaging.enabled=true");
        arguments.add("--retrybox.messaging.outbox-poll-interval=100ms");
        arguments.add("--retrybox.messaging.publisher-lease=10s");
        arguments.add("--retrybox.messaging.publish-confirm-timeout=2s");
        arguments.add("--retrybox.messaging.publish-initial-backoff=100ms");
        arguments.add("--retrybox.messaging.publish-max-backoff=1s");
        arguments.add("--retrybox.messaging.consumer-retry-delay=500ms");
        arguments.add("--retrybox.messaging.consumer-max-retries=4");

        SpringApplicationBuilder builder = new SpringApplicationBuilder(RetryBoxApplication.class);
        if (blockingHandler) {
            builder.sources(BlockingHandlerReplacement.class);
        }
        return builder.web(WebApplicationType.NONE).run(arguments.toArray(String[]::new));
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

    private static boolean handlerStarted() {
        try {
            return BlockingEmailHandler.started.await(0, TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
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

    @TestConfiguration(proxyBeanMethods = false)
    static class BlockingHandlerReplacement {

        @Bean
        JobHandler blockingEmailHandler() {
            return new BlockingEmailHandler();
        }

        @Bean
        static BeanFactoryPostProcessor removeDefaultEmailHandler() {
            return beanFactory -> {
                var registry = (BeanDefinitionRegistry) beanFactory;
                if (registry.containsBeanDefinition("emailNotificationJobHandler")) {
                    registry.removeBeanDefinition("emailNotificationJobHandler");
                }
            };
        }
    }

    static class BlockingEmailHandler implements JobHandler {

        private static volatile CountDownLatch started = new CountDownLatch(1);
        private static volatile CountDownLatch release = new CountDownLatch(1);

        static void reset() {
            started = new CountDownLatch(1);
            release = new CountDownLatch(1);
        }

        static void release() {
            release.countDown();
        }

        @Override
        public JobType type() {
            return JobType.EMAIL_NOTIFICATION;
        }

        @Override
        public void handle(JobExecutionContext context) {
            started.countDown();
            while (true) {
                try {
                    if (release.await(50, TimeUnit.MILLISECONDS)) {
                        return;
                    }
                } catch (InterruptedException exception) {
                    // Simulate a process that cannot observe cooperative interruption.
                    Thread.interrupted();
                }
            }
        }
    }
}
