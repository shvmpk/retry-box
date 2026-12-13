package com.shvmpk.retrybox.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.shvmpk.retrybox.RetryBoxApplication;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobService;
import com.shvmpk.retrybox.job.application.JobSubmissionCommand;
import com.shvmpk.retrybox.job.application.JobSubmissionResult;
import com.shvmpk.retrybox.job.domain.AttemptOutcome;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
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
 * Proves the shutdown contract: an in-flight handler is allowed to finish within the grace period,
 * the runtime stops claiming new work before the drain starts, and work accepted but not claimed
 * remains durable for the next worker.
 */
@SpringBootTest(properties = {"retrybox.worker.enabled=false", "retrybox.messaging.enabled=false"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GracefulShutdownIntegrationTest extends PostgresTestSupport {

    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(30);

    @Autowired
    private JobService jobService;

    @Autowired
    private JobRepository repository;

    @Test
    void drainsInFlightWorkWithoutClaimingNewJobs() throws Exception {
        BlockingEmailHandler.reset();
        ConfigurableApplicationContext worker = startWorker();
        ExecutorService closer = Executors.newSingleThreadExecutor();
        try {
            UUID inFlight = submit("graceful-in-flight", 0);
            await("handler starts", BlockingEmailHandler::started);
            awaitJob(inFlight, JobStatus.RUNNING);

            Future<?> closing = closer.submit(worker::close);
            WorkerState state = worker.getBean(WorkerState.class);
            await("worker stops accepting work", state::isStopping);

            UUID acceptedDuringDrain = submit("graceful-accepted-during-drain", 1);
            Thread.sleep(500);
            assertThat(repository.findById(acceptedDuringDrain).orElseThrow().status())
                    .isEqualTo(JobStatus.PENDING);
            assertThat(repository.findAttempts(acceptedDuringDrain)).isEmpty();

            BlockingEmailHandler.release();
            closing.get(15, TimeUnit.SECONDS);

            Job completed = awaitJob(inFlight, JobStatus.COMPLETED);
            assertThat(completed.attemptCount()).isEqualTo(1);
            assertThat(repository.findAttempts(inFlight)).hasSize(1);
            assertThat(repository.findAttempts(inFlight).get(0).outcome()).isEqualTo(AttemptOutcome.SUCCEEDED);
            assertThat(repository.findById(acceptedDuringDrain).orElseThrow().status())
                    .isEqualTo(JobStatus.PENDING);

            try (ConfigurableApplicationContext restarted = startWorker()) {
                assertThat(restarted.isActive()).isTrue();
                awaitJob(acceptedDuringDrain, JobStatus.COMPLETED);
            }
            assertThat(repository.findAttempts(acceptedDuringDrain)).hasSize(1);
        } finally {
            BlockingEmailHandler.release();
            closer.shutdownNow();
            if (worker.isActive()) {
                worker.close();
            }
        }
    }

    private UUID submit(String idempotencyKey, int index) {
        JobSubmissionResult result = jobService.submit(new JobSubmissionCommand(
                JobFixtures.TENANT,
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"graceful%d@example.com\",\"subject\":\"Graceful shutdown\"}".formatted(index),
                null,
                null,
                null,
                null,
                idempotencyKey));
        return result.job().id();
    }

    private ConfigurableApplicationContext startWorker() {
        List<String> arguments = new ArrayList<>();
        arguments.add("--spring.main.banner-mode=off");
        arguments.add("--spring.flyway.enabled=false");
        arguments.add("--spring.datasource.url=" + POSTGRES.getJdbcUrl());
        arguments.add("--spring.datasource.username=" + POSTGRES.getUsername());
        arguments.add("--spring.datasource.password=" + POSTGRES.getPassword());
        arguments.add("--spring.datasource.hikari.maximum-pool-size=4");
        arguments.add("--spring.lifecycle.timeout-per-shutdown-phase=10s");
        arguments.add("--retrybox.worker.enabled=true");
        arguments.add("--retrybox.worker.concurrency=1");
        arguments.add("--retrybox.worker.queue-capacity=0");
        arguments.add("--retrybox.worker.poll-interval=50ms");
        arguments.add("--retrybox.worker.lease-duration=5s");
        arguments.add("--retrybox.worker.heartbeat-interval=500ms");
        arguments.add("--retrybox.worker.max-execution-time=30s");
        arguments.add("--retrybox.worker.shutdown-grace=5s");
        arguments.add("--retrybox.recovery.sweep-interval=200ms");
        arguments.add("--retrybox.recovery.retry-sweep-interval=100ms");
        arguments.add("--retrybox.messaging.enabled=false");

        return new SpringApplicationBuilder(RetryBoxApplication.class)
                .sources(BlockingHandlerReplacement.class)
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
                Thread.sleep(50);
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
                BeanDefinitionRegistry registry = (BeanDefinitionRegistry) beanFactory;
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

        static boolean started() {
            return started.getCount() == 0;
        }

        @Override
        public JobType type() {
            return JobType.EMAIL_NOTIFICATION;
        }

        @Override
        public void handle(JobExecutionContext context) throws InterruptedException {
            started.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Test handler was not released before the shutdown deadline");
            }
        }
    }
}
