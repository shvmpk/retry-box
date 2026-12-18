package com.shvmpk.retrybox.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.shvmpk.retrybox.RetryBoxApplication;
import com.shvmpk.retrybox.execution.JobExecutionContext;
import com.shvmpk.retrybox.execution.JobHandler;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobService;
import com.shvmpk.retrybox.job.application.JobSubmissionCommand;
import com.shvmpk.retrybox.job.domain.Job;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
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
 * Proves that a long-running handler occupies only one consumer lane. Prefetched notifications must
 * not sit behind it in a consumer-local buffer while other lanes could execute them, otherwise a
 * single slow demo or integration job makes unrelated work wait until it finishes.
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
class ConsumerLivenessIntegrationTest extends RabbitTestSupport {

    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(30);

    @Autowired
    private JobService jobService;

    @Autowired
    private JobRepository repository;

    @Autowired
    private AmqpAdmin amqpAdmin;

    @BeforeEach
    void resetBrokerQueues() {
        amqpAdmin.purgeQueue(RabbitMessagingConfig.READY_QUEUE, false);
        amqpAdmin.purgeQueue(RabbitMessagingConfig.DEAD_LETTER_QUEUE, false);
    }

    @Test
    void longRunningHandlerDoesNotBlockOtherConsumerLanes() throws Exception {
        BlockingEmailHandler.reset();
        try (ConfigurableApplicationContext worker = startWorker()) {
            UUID blocker = submitEmail("consumer-liveness-blocker");
            try {
                await("blocking handler starts", BlockingEmailHandler::started);
                awaitJob(blocker, JobStatus.RUNNING);

                List<UUID> quickJobs = new ArrayList<>();
                for (int index = 0; index < 12; index++) {
                    quickJobs.add(submitReport("consumer-liveness-report-" + index, index));
                }

                for (UUID quickJob : quickJobs) {
                    awaitJob(quickJob, JobStatus.COMPLETED);
                }
                assertThat(repository.findById(blocker).orElseThrow().status()).isEqualTo(JobStatus.RUNNING);
            } finally {
                BlockingEmailHandler.release();
            }

            awaitJob(blocker, JobStatus.COMPLETED);
        }
    }

    private UUID submitEmail(String idempotencyKey) {
        return jobService
                .submit(new JobSubmissionCommand(
                        JobFixtures.TENANT,
                        JobType.EMAIL_NOTIFICATION,
                        "{\"recipient\":\"user@example.com\",\"subject\":\"Consumer liveness\"}",
                        null,
                        null,
                        null,
                        null,
                        idempotencyKey))
                .job()
                .id();
    }

    private UUID submitReport(String idempotencyKey, int index) {
        return jobService
                .submit(new JobSubmissionCommand(
                        JobFixtures.TENANT,
                        JobType.REPORT_GENERATION,
                        "{\"reportId\":\"liveness-%d\",\"format\":\"PDF\"}".formatted(index),
                        null,
                        null,
                        null,
                        null,
                        idempotencyKey))
                .job()
                .id();
    }

    private ConfigurableApplicationContext startWorker() {
        List<String> arguments = new ArrayList<>();
        arguments.add("--spring.main.banner-mode=off");
        arguments.add("--spring.main.web-application-type=none");
        arguments.add("--spring.flyway.enabled=false");
        arguments.add("--spring.lifecycle.timeout-per-shutdown-phase=5s");
        arguments.add("--spring.datasource.url=" + POSTGRES.getJdbcUrl());
        arguments.add("--spring.datasource.username=" + POSTGRES.getUsername());
        arguments.add("--spring.datasource.password=" + POSTGRES.getPassword());
        arguments.add("--spring.datasource.hikari.maximum-pool-size=4");
        arguments.add("--spring.amqp.rabbitmq.host=" + RABBIT.getHost());
        arguments.add("--spring.amqp.rabbitmq.port=" + amqpPort());
        arguments.add("--spring.amqp.rabbitmq.username=" + RABBIT.getAdminUsername());
        arguments.add("--spring.amqp.rabbitmq.password=" + RABBIT.getAdminPassword());
        arguments.add("--retrybox.worker.enabled=true");
        arguments.add("--retrybox.worker.concurrency=2");
        arguments.add("--retrybox.worker.queue-capacity=2");
        arguments.add("--retrybox.worker.lease-duration=30s");
        arguments.add("--retrybox.worker.heartbeat-interval=1s");
        arguments.add("--retrybox.worker.max-execution-time=60s");
        arguments.add("--retrybox.worker.shutdown-grace=3s");
        arguments.add("--retrybox.recovery.sweep-interval=500ms");
        arguments.add("--retrybox.recovery.retry-sweep-interval=200ms");
        arguments.add("--retrybox.messaging.enabled=true");
        arguments.add("--retrybox.messaging.outbox-poll-interval=50ms");
        arguments.add("--retrybox.messaging.publisher-lease=10s");
        arguments.add("--retrybox.messaging.consumer-retry-delay=500ms");
        arguments.add("--retrybox.messaging.consumer-max-retries=4");
        arguments.add("--retrybox.messaging.publish-confirm-timeout=2s");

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
            if (!release.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Test handler was not released");
            }
        }
    }
}
