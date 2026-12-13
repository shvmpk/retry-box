package com.shvmpk.retrybox.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobService;
import com.shvmpk.retrybox.job.application.JobSubmissionCommand;
import com.shvmpk.retrybox.job.application.JobSubmissionResult;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.PostgresTestSupport;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Proves that the configured worker concurrency, not the number of pending jobs, bounds how many
 * handlers execute at the same time.
 */
@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=true",
            "retrybox.messaging.enabled=false",
            "retrybox.worker.concurrency=2",
            "retrybox.worker.queue-capacity=2",
            "retrybox.worker.poll-interval=50ms",
            "retrybox.worker.lease-duration=5s",
            "retrybox.worker.heartbeat-interval=500ms",
            "retrybox.worker.max-execution-time=30s",
            "retrybox.worker.shutdown-grace=3s",
            "retrybox.recovery.sweep-interval=200ms",
            "retrybox.recovery.retry-sweep-interval=100ms"
        })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class WorkerConcurrencyLimitIntegrationTest extends PostgresTestSupport {

    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(30);

    @Autowired
    private JobService jobService;

    @Autowired
    private JobRepository repository;

    @Autowired
    private TrackingEmailHandler handler;

    @BeforeEach
    void resetHandler() {
        handler.reset();
    }

    @Test
    void neverRunsMoreHandlersThanTheConfiguredConcurrency() {
        int jobs = 10;
        List<UUID> jobIds = new ArrayList<>();
        for (int index = 0; index < jobs; index++) {
            JobSubmissionResult result = jobService.submit(new JobSubmissionCommand(
                    JobFixtures.TENANT,
                    JobType.EMAIL_NOTIFICATION,
                    "{\"recipient\":\"user%d@example.com\",\"subject\":\"Concurrency\"}".formatted(index),
                    null,
                    null,
                    null,
                    null,
                    "concurrency-" + index));
            jobIds.add(result.job().id());
        }

        for (UUID jobId : jobIds) {
            Job completed = awaitJob(jobId);
            assertThat(completed.status()).isEqualTo(JobStatus.COMPLETED);
            assertThat(repository.findAttempts(jobId)).hasSize(1);
        }

        assertThat(handler.maxInFlight()).isEqualTo(2);
        assertThat(handler.executions()).isEqualTo(jobs);
    }

    private Job awaitJob(UUID jobId) {
        await(
                "job " + jobId + " completes",
                () -> repository
                        .findById(jobId)
                        .map(job -> job.status().isTerminal())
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
    static class TrackingHandlerReplacement {

        @Bean
        TrackingEmailHandler trackingEmailHandler() {
            return new TrackingEmailHandler();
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

    static class TrackingEmailHandler implements JobHandler {

        private final AtomicInteger inFlight = new AtomicInteger();
        private final AtomicInteger maxInFlight = new AtomicInteger();
        private final AtomicInteger executions = new AtomicInteger();

        void reset() {
            inFlight.set(0);
            maxInFlight.set(0);
            executions.set(0);
        }

        int maxInFlight() {
            return maxInFlight.get();
        }

        int executions() {
            return executions.get();
        }

        @Override
        public JobType type() {
            return JobType.EMAIL_NOTIFICATION;
        }

        @Override
        public void handle(JobExecutionContext context) throws Exception {
            executions.incrementAndGet();
            int current = inFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(current, Math::max);
            try {
                TimeUnit.MILLISECONDS.sleep(250);
            } finally {
                inFlight.decrementAndGet();
            }
        }
    }
}
