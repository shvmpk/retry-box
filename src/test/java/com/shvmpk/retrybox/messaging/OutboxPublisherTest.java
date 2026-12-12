package com.shvmpk.retrybox.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.outbox.OutboxEvent;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import com.shvmpk.retrybox.platform.JsonCodec;
import com.shvmpk.retrybox.support.TestProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class OutboxPublisherTest {

    private static final Instant NOW = Instant.parse("2026-05-01T10:00:00Z");

    @Mock
    private OutboxRepository outboxRepository;

    @Mock
    private JobNotificationPublisher notificationPublisher;

    @Mock
    private MessagingMetrics metrics;

    private OutboxPublisher publisher;
    private RetryBoxProperties properties;
    private JsonCodec jsonCodec;

    @BeforeEach
    void setUp() {
        properties = TestProperties.defaults();
        jsonCodec = new JsonCodec(new ObjectMapper());
        publisher = new OutboxPublisher(
                outboxRepository,
                notificationPublisher,
                properties,
                jsonCodec,
                metrics,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void publishesClaimedEventsAndMarksThemPublished() {
        OutboxEvent event = event(1);
        when(outboxRepository.claimPending(
                        NOW,
                        properties.messaging().publisherLease(),
                        properties.messaging().publisherBatchSize()))
                .thenReturn(List.of(event));

        publisher.publishDue();

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(notificationPublisher).publishReady(body.capture(), eq(event.id().toString()));
        assertThat(jsonCodec.readTree(body.getValue()).get("jobId").asString())
                .isEqualTo(event.aggregateId().toString());
        verify(outboxRepository).markPublished(event.id(), NOW);
        verify(metrics).outboxPublished();
    }

    @Test
    void failedPublishBacksOffAndDefersTheRestOfTheClaimedBatch() {
        OutboxEvent first = event(1);
        OutboxEvent second = event(2);
        when(outboxRepository.claimPending(
                        NOW,
                        properties.messaging().publisherLease(),
                        properties.messaging().publisherBatchSize()))
                .thenReturn(List.of(first, second));
        org.mockito.Mockito.doThrow(new IllegalStateException("broker unavailable"))
                .when(notificationPublisher)
                .publishReady(anyString(), eq(first.id().toString()));

        publisher.publishDue();

        verify(outboxRepository)
                .markFailed(first.id(), NOW.plus(properties.messaging().publishInitialBackoff()), "broker unavailable");
        verify(outboxRepository)
                .markFailed(
                        second.id(),
                        NOW.plus(properties.messaging().publishInitialBackoff()),
                        "Deferred after an earlier publish failure");
        verify(notificationPublisher, never())
                .publishReady(anyString(), eq(second.id().toString()));
        verify(outboxRepository, never()).markPublished(any(), any());
        verify(metrics).outboxPublishFailed();
    }

    @Test
    void doesNothingWhenTheOutboxIsEmpty() {
        when(outboxRepository.claimPending(any(Instant.class), any(Duration.class), anyInt()))
                .thenReturn(List.of());

        publisher.publishDue();

        verifyNoInteractions(notificationPublisher);
        verify(outboxRepository, never()).markPublished(any(), any());
    }

    private OutboxEvent event(int attempts) {
        UUID id = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        return new OutboxEvent(
                id,
                "JOB",
                jobId,
                "JOB_READY",
                jsonCodec.write(java.util.Map.of("jobId", jobId.toString())),
                NOW,
                NOW,
                null,
                attempts,
                NOW,
                null);
    }
}
