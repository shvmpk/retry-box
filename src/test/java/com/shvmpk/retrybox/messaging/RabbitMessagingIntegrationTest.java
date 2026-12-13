package com.shvmpk.retrybox.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobService;
import com.shvmpk.retrybox.job.application.JobSubmissionCommand;
import com.shvmpk.retrybox.job.application.JobSubmissionResult;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;
import com.shvmpk.retrybox.outbox.OutboxEvents;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import com.shvmpk.retrybox.platform.JsonCodec;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.RabbitTestSupport;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbitmq.client.RabbitAmqpTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;

@SpringBootTest(
        properties = {
            "retrybox.worker.enabled=true",
            "retrybox.messaging.enabled=true",
            "retrybox.worker.concurrency=2",
            "retrybox.worker.queue-capacity=2",
            "retrybox.worker.lease-duration=5s",
            "retrybox.worker.heartbeat-interval=1s",
            "retrybox.worker.max-execution-time=30s",
            "retrybox.worker.shutdown-grace=5s",
            "retrybox.recovery.sweep-interval=500ms",
            "retrybox.recovery.retry-sweep-interval=200ms",
            "retrybox.retry.initial-delay=200ms",
            "retrybox.retry.max-delay=1s",
            "retrybox.messaging.outbox-poll-interval=100ms",
            "retrybox.messaging.consumer-prefetch=4",
            "retrybox.messaging.consumer-retry-delay=500ms",
            "retrybox.messaging.consumer-max-retries=4",
            "retrybox.messaging.publish-confirm-timeout=2s"
        })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RabbitMessagingIntegrationTest extends RabbitTestSupport {

    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(20);

    @Autowired
    private JobService jobService;

    @Autowired
    private JobRepository repository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private JobNotificationPublisher notificationPublisher;

    @Autowired
    private JsonCodec jsonCodec;

    @Autowired
    private RabbitAmqpTemplate rabbitTemplate;

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private Clock clock;

    @BeforeEach
    void resetBrokerQueues() {
        amqpAdmin.purgeQueue(RabbitMessagingConfig.READY_QUEUE, false);
        amqpAdmin.purgeQueue(RabbitMessagingConfig.DEAD_LETTER_QUEUE, false);
    }

    @Test
    void publishesOutboxEventAndExecutesJobExactlyOnce() {
        JobSubmissionResult result = jobService.submit(new JobSubmissionCommand(
                JobFixtures.TENANT,
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"user@example.com\",\"subject\":\"Welcome\"}",
                null,
                null,
                null,
                null,
                "messaging-success"));

        Job completed = awaitJob(result.job().id(), JobStatus.COMPLETED);
        assertThat(completed.attemptCount()).isEqualTo(1);
        assertThat(repository.findAttempts(completed.id())).hasSize(1);
        await("outbox event is marked published", () -> pendingOutboxEvents() == 0);
    }

    @Test
    void duplicateNotificationForCompletedJobIsAcknowledgedWithoutAnotherAttempt() throws Exception {
        JobSubmissionResult result = jobService.submit(new JobSubmissionCommand(
                JobFixtures.TENANT,
                JobType.REPORT_GENERATION,
                "{\"reportId\":\"report-1\",\"format\":\"PDF\"}",
                null,
                null,
                null,
                null,
                "messaging-duplicate"));
        Job completed = awaitJob(result.job().id(), JobStatus.COMPLETED);
        await("initial outbox event is published", () -> pendingOutboxEvents() == 0);

        notificationPublisher.publishReady(
                notificationBody(completed.id()), UUID.randomUUID().toString());
        Thread.sleep(750);

        Job reloaded = repository.findById(completed.id()).orElseThrow();
        assertThat(reloaded.status()).isEqualTo(JobStatus.COMPLETED);
        assertThat(reloaded.attemptCount()).isEqualTo(1);
        assertThat(repository.findAttempts(completed.id())).hasSize(1);
        assertThat(queueDepth(RabbitMessagingConfig.DEAD_LETTER_QUEUE)).isZero();
    }

    @Test
    void concurrentDuplicateNotificationsForTheSameJobProduceOneAttempt() throws Exception {
        JobSubmissionResult result = jobService.submit(new JobSubmissionCommand(
                JobFixtures.TENANT,
                JobType.EMAIL_NOTIFICATION,
                "{\"recipient\":\"user@example.com\",\"subject\":\"Duplicate race\"}",
                null,
                null,
                null,
                null,
                "messaging-duplicate-race"));
        UUID jobId = result.job().id();

        int duplicates = 8;
        ExecutorService executor = Executors.newFixedThreadPool(duplicates);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> publications = new ArrayList<>();
            for (int index = 0; index < duplicates; index++) {
                publications.add(executor.submit(() -> {
                    start.await();
                    notificationPublisher.publishReady(
                            notificationBody(jobId), UUID.randomUUID().toString());
                    return null;
                }));
            }
            start.countDown();
            for (var publication : publications) {
                publication.get(10, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        Job completed = awaitJob(jobId, JobStatus.COMPLETED);
        Thread.sleep(750);

        Job reloaded = repository.findById(completed.id()).orElseThrow();
        assertThat(reloaded.attemptCount()).isEqualTo(1);
        assertThat(repository.findAttempts(jobId)).hasSize(1);
        assertThat(queueDepth(RabbitMessagingConfig.DEAD_LETTER_QUEUE)).isZero();
    }

    @Test
    void republishedOutboxEventAfterPublishCrashIsIdempotent() throws Exception {
        JobSubmissionResult result = jobService.submit(new JobSubmissionCommand(
                JobFixtures.TENANT,
                JobType.FILE_PROCESSING,
                "{\"fileId\":\"file-1\",\"operation\":\"INDEX\"}",
                null,
                null,
                null,
                null,
                "messaging-republish"));
        Job completed = awaitJob(result.job().id(), JobStatus.COMPLETED);
        await("initial outbox event is published", () -> pendingOutboxEvents() == 0);

        Instant now = clock.instant();
        outboxRepository.append(OutboxEvents.jobReady(
                completed.id(),
                completed.type().name(),
                completed.tenantId(),
                now,
                now,
                "PUBLISH_CRASH_SIMULATION",
                jsonCodec));

        await("republished outbox event is marked published", () -> pendingOutboxEvents() == 0);
        Thread.sleep(750);

        Job reloaded = repository.findById(completed.id()).orElseThrow();
        assertThat(reloaded.attemptCount()).isEqualTo(1);
        assertThat(repository.findAttempts(completed.id())).hasSize(1);
    }

    @Test
    void routesMalformedNotificationToBrokerDeadLetterQueue() {
        publishRaw("this is not json");

        await(
                "malformed notification reaches the dead-letter queue",
                () -> queueDepth(RabbitMessagingConfig.DEAD_LETTER_QUEUE) >= 1);
    }

    @Test
    void routesNotificationForUnknownJobToBrokerDeadLetterQueue() {
        notificationPublisher.publishReady(
                "{\"jobId\":\"" + UUID.randomUUID() + "\"}", UUID.randomUUID().toString());

        await(
                "unknown job notification reaches the dead-letter queue",
                () -> queueDepth(RabbitMessagingConfig.DEAD_LETTER_QUEUE) >= 1);
    }

    private void publishRaw(String body) {
        try {
            rabbitTemplate
                    .convertAndSend(
                            RabbitMessagingConfig.EXCHANGE, RabbitMessagingConfig.ROUTING_KEY, body, message -> {
                                MessageProperties properties = message.getMessageProperties();
                                properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                                properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
                                return message;
                            })
                    .get(5, TimeUnit.SECONDS);
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to publish test notification", exception);
        }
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

    private String notificationBody(UUID jobId) {
        return "{\"eventId\":\"" + UUID.randomUUID() + "\",\"jobId\":\"" + jobId + "\"}";
    }

    private long pendingOutboxEvents() {
        return jdbcClient
                .sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL")
                .query(Long.class)
                .single();
    }

    private long queueDepth(String queue) {
        var information = amqpAdmin.getQueueInfo(queue);
        return information == null ? 0 : information.getMessageCount();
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
