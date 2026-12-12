package com.shvmpk.retrybox.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shvmpk.retrybox.outbox.OutboxRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;

class MessagingInventoryMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AmqpAdmin amqpAdmin = mock(AmqpAdmin.class);
    private final OutboxRepository outboxRepository = mock(OutboxRepository.class);

    @Test
    void reportsReadyQueueDeadLetterQueueAndOutboxBacklog() {
        when(amqpAdmin.getQueueInfo(RabbitMessagingConfig.READY_QUEUE))
                .thenReturn(new QueueInformation(RabbitMessagingConfig.READY_QUEUE, 12, 2));
        when(amqpAdmin.getQueueInfo(RabbitMessagingConfig.DEAD_LETTER_QUEUE))
                .thenReturn(new QueueInformation(RabbitMessagingConfig.DEAD_LETTER_QUEUE, 3, 0));
        when(outboxRepository.countPending()).thenReturn(7L);

        new MessagingInventoryMetrics(registry, amqpAdmin, outboxRepository);

        assertThat(registry.get("retrybox.messaging.queue.depth")
                        .tag("queue", RabbitMessagingConfig.READY_QUEUE)
                        .gauge()
                        .value())
                .isEqualTo(12);
        assertThat(registry.get("retrybox.messaging.queue.depth")
                        .tag("queue", RabbitMessagingConfig.DEAD_LETTER_QUEUE)
                        .gauge()
                        .value())
                .isEqualTo(3);
        assertThat(registry.get("retrybox.outbox.pending").gauge().value()).isEqualTo(7);
    }

    @Test
    void reportsUnknownValuesInsteadOfFailingTheScrapeWhenDependenciesAreUnavailable() {
        when(amqpAdmin.getQueueInfo(RabbitMessagingConfig.READY_QUEUE))
                .thenThrow(new IllegalStateException("broker unavailable"));
        when(amqpAdmin.getQueueInfo(RabbitMessagingConfig.DEAD_LETTER_QUEUE)).thenReturn(null);
        when(outboxRepository.countPending()).thenThrow(new IllegalStateException("database unavailable"));

        new MessagingInventoryMetrics(registry, amqpAdmin, outboxRepository);

        assertThat(registry.get("retrybox.messaging.queue.depth")
                        .tag("queue", RabbitMessagingConfig.READY_QUEUE)
                        .gauge()
                        .value())
                .isNaN();
        assertThat(registry.get("retrybox.messaging.queue.depth")
                        .tag("queue", RabbitMessagingConfig.DEAD_LETTER_QUEUE)
                        .gauge()
                        .value())
                .isNaN();
        assertThat(registry.get("retrybox.outbox.pending").gauge().value()).isNaN();
    }
}
