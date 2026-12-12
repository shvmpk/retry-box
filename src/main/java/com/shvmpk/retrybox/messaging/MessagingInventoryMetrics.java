package com.shvmpk.retrybox.messaging;

import com.shvmpk.retrybox.outbox.OutboxRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Publishes broker backlog and outbox backlog metrics.
 *
 * <p>Queue depth is read from the broker's AMQP management extension when scraped, so the value is
 * shared across API and worker instances and survives restarts. Outbox backlog is authoritative in
 * PostgreSQL. A scrape that cannot reach the broker or database reports {@code NaN} instead of
 * failing the whole metrics endpoint; the corresponding counter and log entry still expose the
 * outage.
 */
@Component
@ConditionalOnProperty(prefix = "retrybox.messaging", name = "enabled", havingValue = "true")
public class MessagingInventoryMetrics {

    public MessagingInventoryMetrics(MeterRegistry registry, AmqpAdmin amqpAdmin, OutboxRepository outboxRepository) {
        Gauge.builder(
                        "retrybox.messaging.queue.depth",
                        amqpAdmin,
                        admin -> queueDepth(admin, RabbitMessagingConfig.READY_QUEUE))
                .description("Number of messages waiting in the broker queue")
                .tag("queue", RabbitMessagingConfig.READY_QUEUE)
                .register(registry);

        Gauge.builder(
                        "retrybox.messaging.queue.depth",
                        amqpAdmin,
                        admin -> queueDepth(admin, RabbitMessagingConfig.DEAD_LETTER_QUEUE))
                .description("Number of messages waiting in the broker queue")
                .tag("queue", RabbitMessagingConfig.DEAD_LETTER_QUEUE)
                .register(registry);

        Gauge.builder("retrybox.outbox.pending", outboxRepository, MessagingInventoryMetrics::pendingOutbox)
                .description("Number of committed outbox events that have not been published to the broker")
                .register(registry);
    }

    private static double queueDepth(AmqpAdmin admin, String queue) {
        try {
            QueueInformation information = admin.getQueueInfo(queue);
            return information == null ? Double.NaN : information.getMessageCount();
        } catch (RuntimeException exception) {
            return Double.NaN;
        }
    }

    private static double pendingOutbox(OutboxRepository repository) {
        try {
            return repository.countPending();
        } catch (RuntimeException exception) {
            return Double.NaN;
        }
    }
}
