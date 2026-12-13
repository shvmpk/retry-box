package com.shvmpk.retrybox.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.amqp.Consumer;
import com.rabbitmq.client.amqp.Message;
import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.config.WorkerIdentity;
import com.shvmpk.retrybox.execution.JobExecutor;
import com.shvmpk.retrybox.execution.WorkerState;
import com.shvmpk.retrybox.job.JobRepository;
import com.shvmpk.retrybox.job.application.JobMetrics;
import com.shvmpk.retrybox.job.domain.Job;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import com.shvmpk.retrybox.platform.JsonCodec;
import com.shvmpk.retrybox.support.JobFixtures;
import com.shvmpk.retrybox.support.TestProperties;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class JobMessageConsumerTest {

    private static final Instant NOW = Instant.parse("2026-05-01T10:00:00Z");

    @Mock
    private JobRepository repository;

    @Mock
    private JobExecutor executor;

    @Mock
    private OutboxRepository outboxRepository;

    @Mock
    private WorkerState workerState;

    @Mock
    private JobMetrics jobMetrics;

    @Mock
    private MessagingMetrics messagingMetrics;

    @Mock
    private Message message;

    @Mock
    private Consumer.Context context;

    private JobMessageConsumer consumer;
    private JsonCodec jsonCodec;
    private RetryBoxProperties properties;

    @BeforeEach
    void setUp() {
        properties = TestProperties.defaults();
        jsonCodec = new JsonCodec(new ObjectMapper());
        consumer = new JobMessageConsumer(
                repository,
                executor,
                outboxRepository,
                new WorkerIdentity(),
                workerState,
                properties,
                jsonCodec,
                jobMetrics,
                messagingMetrics,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void requeuesWhenWorkerIsNotAcceptingWork() {
        when(workerState.isAcceptingWork()).thenReturn(false);

        consumer.consume(message, context);

        verify(context).requeue();
        verify(repository, never()).claimById(any(), any(), anyString(), any());
    }

    @Test
    void discardsMalformedNotificationWithoutTouchingDatabase() {
        when(workerState.isAcceptingWork()).thenReturn(true);
        when(message.body()).thenReturn("this is not json".getBytes(StandardCharsets.UTF_8));
        when(message.messageIdAsString()).thenReturn("message-1");

        consumer.consume(message, context);

        verify(context).discard();
        verify(messagingMetrics).poisonMessage();
        verify(repository, never()).claimById(any(), any(), anyString(), any());
    }

    @Test
    void discardsNotificationForUnknownJob() {
        UUID jobId = UUID.randomUUID();
        when(workerState.isAcceptingWork()).thenReturn(true);
        when(message.body()).thenReturn(notification(jobId).getBytes(StandardCharsets.UTF_8));
        when(message.messageIdAsString()).thenReturn("message-1");
        when(repository.claimById(eq(jobId), eq(NOW), anyString(), any())).thenReturn(Optional.empty());
        when(repository.findById(jobId)).thenReturn(Optional.empty());

        consumer.consume(message, context);

        verify(context).discard();
        verify(messagingMetrics).poisonMessage();
    }

    @Test
    void acceptsDuplicateNotificationForCompletedJob() {
        Job completed = completedJob();
        when(workerState.isAcceptingWork()).thenReturn(true);
        when(message.body()).thenReturn(notification(completed.id()).getBytes(StandardCharsets.UTF_8));
        when(message.messageIdAsString()).thenReturn("message-1");
        when(repository.claimById(eq(completed.id()), eq(NOW), anyString(), any()))
                .thenReturn(Optional.empty());
        when(repository.findById(completed.id())).thenReturn(Optional.of(completed));

        consumer.consume(message, context);

        verify(context).accept();
        verify(messagingMetrics).duplicateNotification();
        verify(executor, never()).execute(any());
    }

    @Test
    void reschedulesNotificationThatArrivedBeforeItsExecutionTime() {
        Job future = pendingJob(NOW.plusSeconds(30));
        when(workerState.isAcceptingWork()).thenReturn(true);
        when(message.body()).thenReturn(notification(future.id()).getBytes(StandardCharsets.UTF_8));
        when(message.messageIdAsString()).thenReturn("message-1");
        when(repository.claimById(eq(future.id()), eq(NOW), anyString(), any())).thenReturn(Optional.empty());
        when(repository.findById(future.id())).thenReturn(Optional.of(future));

        consumer.consume(message, context);

        verify(outboxRepository).append(any());
        ArgumentCaptor<com.shvmpk.retrybox.outbox.OutboxEvent> event =
                ArgumentCaptor.forClass(com.shvmpk.retrybox.outbox.OutboxEvent.class);
        verify(outboxRepository).append(event.capture());
        assertThat(event.getValue().availableAt()).isEqualTo(NOW.plusSeconds(30));
        assertThat(event.getValue().payload()).contains("DEFERRED_NOTIFICATION");
        verify(context).accept();
    }

    @Test
    void delaysTransientFailureUntilDeliveryBudgetIsExhausted() {
        UUID jobId = UUID.randomUUID();
        when(workerState.isAcceptingWork()).thenReturn(true);
        when(message.body()).thenReturn(notification(jobId).getBytes(StandardCharsets.UTF_8));
        when(message.messageIdAsString()).thenReturn("message-1");
        when(message.deliveryCount()).thenReturn(1L);
        when(repository.claimById(eq(jobId), eq(NOW), anyString(), any()))
                .thenThrow(new IllegalStateException("database unavailable"));

        consumer.consume(message, context);

        verify(context).delayedRetry(properties.messaging().consumerRetryDelay(), true);
        verify(messagingMetrics).notificationRetried();
        verify(context, never()).accept();
    }

    @Test
    void deadLettersAfterDeliveryBudgetIsExhausted() {
        UUID jobId = UUID.randomUUID();
        when(workerState.isAcceptingWork()).thenReturn(true);
        when(message.body()).thenReturn(notification(jobId).getBytes(StandardCharsets.UTF_8));
        when(message.messageIdAsString()).thenReturn("message-1");
        when(message.deliveryCount()).thenReturn((long) properties.messaging().consumerMaxRetries());
        when(repository.claimById(eq(jobId), eq(NOW), anyString(), any()))
                .thenThrow(new IllegalStateException("database unavailable"));

        consumer.consume(message, context);

        verify(context).discard();
        verify(messagingMetrics).notificationDeadLettered();
        verify(context, never()).delayedRetry(any(java.time.Duration.class), eq(true));
    }

    @Test
    void acceptsOnlyRecordedOutcomes() {
        Job job = pendingJob(NOW);
        com.shvmpk.retrybox.job.domain.ClaimedJob claimed =
                new com.shvmpk.retrybox.job.domain.ClaimedJob(job, UUID.randomUUID(), 1);
        when(workerState.isAcceptingWork()).thenReturn(true);
        when(message.body()).thenReturn(notification(job.id()).getBytes(StandardCharsets.UTF_8));
        when(message.messageIdAsString()).thenReturn("message-1");
        when(repository.claimById(eq(job.id()), eq(NOW), anyString(), any())).thenReturn(Optional.of(claimed));
        when(executor.execute(claimed)).thenReturn(false);
        when(message.deliveryCount()).thenReturn(1L);

        consumer.consume(message, context);

        verify(context).delayedRetry(properties.messaging().consumerRetryDelay(), true);
        verify(context, never()).accept();
    }

    private String notification(UUID jobId) {
        return jsonCodec.write(java.util.Map.of("jobId", jobId.toString()));
    }

    private static Job completedJob() {
        Job pending = pendingJob(NOW);
        return new Job(
                pending.id(),
                pending.tenantId(),
                pending.type(),
                pending.payload(),
                pending.payloadSchemaVersion(),
                pending.payloadHash(),
                JobStatus.COMPLETED,
                pending.priority(),
                1,
                pending.maxAttempts(),
                pending.nextExecutionAt(),
                pending.createdAt(),
                pending.updatedAt(),
                pending.startedAt(),
                NOW,
                null,
                null,
                pending.claimGeneration(),
                pending.idempotencyKey(),
                null,
                null,
                0L);
    }

    private static Job pendingJob(Instant nextExecutionAt) {
        Job job = JobFixtures.pending("{\"recipient\":\"user@example.com\",\"subject\":\"Welcome\"}", 5, NOW);
        return new Job(
                job.id(),
                job.tenantId(),
                job.type(),
                job.payload(),
                job.payloadSchemaVersion(),
                job.payloadHash(),
                JobStatus.PENDING,
                job.priority(),
                0,
                job.maxAttempts(),
                nextExecutionAt,
                job.createdAt(),
                job.updatedAt(),
                null,
                null,
                null,
                null,
                0L,
                job.idempotencyKey(),
                null,
                null,
                0L);
    }
}
