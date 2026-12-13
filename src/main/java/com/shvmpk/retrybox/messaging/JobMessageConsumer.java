package com.shvmpk.retrybox.messaging;

import com.rabbitmq.client.amqp.Consumer;
import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.config.WorkerIdentity;
import com.shvmpk.retrybox.execution.JobExecutor;
import com.shvmpk.retrybox.execution.WorkerState;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobMetrics;
import com.shvmpk.retrybox.job.domain.ClaimedJob;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.outbox.OutboxEvents;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import com.shvmpk.retrybox.platform.JsonCodec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Consumes job-ready notifications and executes the referenced job.
 *
 * <p>The database remains the source of truth. Each notification attempts an atomic targeted claim;
 * if another worker already owns or completed the job, the notification is acknowledged as a
 * duplicate. A notification is settled only after the executor reports that the attempt outcome was
 * safely recorded (or that ownership was lost and recovery now owns the job).
 *
 * <p>Transient infrastructure failures use the broker's delayed retry support, so a database
 * outage does not spin on the same message. Malformed and permanently undeliverable notifications
 * are discarded into the broker dead-letter queue. A business-level job failure is not a message
 * failure: it is persisted as a job outcome and the notification is accepted normally.
 */
@Component
@ConditionalOnProperty(prefix = "retrybox.messaging", name = "enabled", havingValue = "true")
public class JobMessageConsumer {

    private static final Logger log = LoggerFactory.getLogger(JobMessageConsumer.class);
    private static final int MAX_ERROR_LENGTH = 1024;

    private final JobRepository repository;
    private final JobExecutor executor;
    private final OutboxRepository outboxRepository;
    private final WorkerIdentity workerIdentity;
    private final WorkerState workerState;
    private final RetryBoxProperties.Worker workerConfig;
    private final RetryBoxProperties.Messaging messagingConfig;
    private final JsonCodec jsonCodec;
    private final JobMetrics jobMetrics;
    private final MessagingMetrics messagingMetrics;
    private final Clock clock;

    public JobMessageConsumer(
            JobRepository repository,
            JobExecutor executor,
            OutboxRepository outboxRepository,
            WorkerIdentity workerIdentity,
            WorkerState workerState,
            RetryBoxProperties properties,
            JsonCodec jsonCodec,
            JobMetrics jobMetrics,
            MessagingMetrics messagingMetrics,
            Clock clock) {
        this.repository = repository;
        this.executor = executor;
        this.outboxRepository = outboxRepository;
        this.workerIdentity = workerIdentity;
        this.workerState = workerState;
        this.workerConfig = properties.worker();
        this.messagingConfig = properties.messaging();
        this.jsonCodec = jsonCodec;
        this.jobMetrics = jobMetrics;
        this.messagingMetrics = messagingMetrics;
        this.clock = clock;
    }

    @RabbitListener(
            queues = RabbitMessagingConfig.READY_QUEUE,
            ackMode = "MANUAL",
            concurrency = "${retrybox.worker.concurrency:4}",
            autoStartup = "${retrybox.worker.enabled:true}")
    public void consume(com.rabbitmq.client.amqp.Message message, Consumer.Context context) {
        String messageId = message.messageIdAsString();
        if (!workerState.isAcceptingWork()) {
            context.requeue();
            return;
        }

        UUID jobId;
        try {
            jobId = parseJobId(message);
        } catch (RuntimeException exception) {
            messagingMetrics.poisonMessage();
            log.atWarn()
                    .addKeyValue("messageId", messageId)
                    .log("Discarding malformed job notification to the dead-letter queue", exception);
            context.discard();
            return;
        }

        try {
            Instant now = clock.instant();
            Optional<ClaimedJob> claimed =
                    repository.claimById(jobId, now, workerIdentity.workerId(), workerConfig.leaseDuration());

            if (claimed.isEmpty()) {
                handleUnclaimableNotification(message, jobId, now, context);
                return;
            }

            jobMetrics.jobClaimed(claimed.get().job().type());
            messagingMetrics.notificationConsumed();
            boolean recorded = executor.execute(claimed.get());
            if (recorded) {
                context.accept();
            } else {
                // The outcome was not recorded. Prefer delayed redelivery over a tight requeue loop;
                // lease recovery remains the final safety net if delivery is exhausted.
                retryOrDeadLetter(message, context, "Outcome was not persisted");
            }
        } catch (RuntimeException exception) {
            log.atError()
                    .addKeyValue("jobId", jobId)
                    .addKeyValue("messageId", messageId)
                    .log("Job notification processing failed; scheduling a delayed retry", exception);
            retryOrDeadLetter(message, context, exception.getMessage());
        }
    }

    private void handleUnclaimableNotification(
            com.rabbitmq.client.amqp.Message message, UUID jobId, Instant now, Consumer.Context context) {
        Optional<Job> existing = repository.findById(jobId);
        if (existing.isEmpty()) {
            messagingMetrics.poisonMessage();
            log.atWarn()
                    .addKeyValue("jobId", jobId)
                    .addKeyValue("messageId", message.messageIdAsString())
                    .log("Notification references a job that does not exist; discarding to the dead-letter queue");
            context.discard();
            return;
        }

        Job job = existing.get();
        if (job.status() == JobStatus.PENDING && job.nextExecutionAt().isAfter(now)) {
            // Defensive path for a notification that arrived before the job became due. Re-emit
            // the outbox event at the job's deadline instead of tight-looping through the broker.
            outboxRepository.append(OutboxEvents.jobReady(
                    job.id(),
                    job.type().name(),
                    job.tenantId(),
                    job.nextExecutionAt(),
                    now,
                    "DEFERRED_NOTIFICATION",
                    jsonCodec));
            log.atInfo()
                    .addKeyValue("jobId", jobId)
                    .addKeyValue("nextExecutionAt", job.nextExecutionAt())
                    .log("Notification arrived before the scheduled time; re-scheduled through the outbox");
        } else {
            messagingMetrics.duplicateNotification();
            log.atDebug()
                    .addKeyValue("jobId", jobId)
                    .addKeyValue("status", job.status())
                    .log("Ignoring duplicate job notification");
        }

        context.accept();
    }

    private void retryOrDeadLetter(com.rabbitmq.client.amqp.Message message, Consumer.Context context, String error) {
        long deliveryCount = message.deliveryCount();
        if (deliveryCount >= messagingConfig.consumerMaxRetries()) {
            messagingMetrics.notificationDeadLettered();
            log.atError()
                    .addKeyValue("messageId", message.messageIdAsString())
                    .addKeyValue("deliveryCount", deliveryCount)
                    .addKeyValue("error", truncate(error))
                    .log("Notification exhausted its delivery budget and was moved to the dead-letter queue");
            context.discard();
            return;
        }

        try {
            messagingMetrics.notificationRetried();
            context.delayedRetry(messagingConfig.consumerRetryDelay(), true);
        } catch (RuntimeException exception) {
            log.atError()
                    .addKeyValue("messageId", message.messageIdAsString())
                    .addKeyValue("deliveryCount", deliveryCount)
                    .log("Delayed retry failed; returning the notification to the ready queue", exception);
            context.requeue();
        }
    }

    private UUID parseJobId(com.rabbitmq.client.amqp.Message message) {
        String body = new String(message.body(), StandardCharsets.UTF_8);
        JsonNode json = jsonCodec.readTree(body);
        if (!json.isObject()) {
            throw new IllegalArgumentException("Notification body must be a JSON object");
        }
        JsonNode jobId = json.get("jobId");
        if (jobId == null || !jobId.isString()) {
            throw new IllegalArgumentException("Notification is missing a string jobId");
        }
        return UUID.fromString(jobId.asString());
    }

    private static String truncate(String value) {
        if (value == null) {
            return "notification processing failed";
        }
        return value.length() <= MAX_ERROR_LENGTH ? value : value.substring(0, MAX_ERROR_LENGTH - 3) + "...";
    }
}
