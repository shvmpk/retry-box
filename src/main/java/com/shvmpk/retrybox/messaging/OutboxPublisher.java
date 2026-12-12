package com.shvmpk.retrybox.messaging;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.outbox.OutboxEvent;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import com.shvmpk.retrybox.platform.JsonCodec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Publishes committed outbox rows to RabbitMQ.
 *
 * <p>Rows are claimed with a short database transaction, then published outside any transaction
 * using publisher confirms. A crash after the broker accepts a message but before
 * {@code markPublished} leaves the row eligible again after the publisher lease; duplicate
 * notifications are therefore expected and handled by the consumer.
 */
@Component
@ConditionalOnProperty(prefix = "retrybox.messaging", name = "enabled", havingValue = "true")
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final int MAX_ERROR_LENGTH = 2048;

    private final OutboxRepository outboxRepository;
    private final JobNotificationPublisher notificationPublisher;
    private final RetryBoxProperties.Messaging config;
    private final JsonCodec jsonCodec;
    private final MessagingMetrics metrics;
    private final Clock clock;

    public OutboxPublisher(
            OutboxRepository outboxRepository,
            JobNotificationPublisher notificationPublisher,
            RetryBoxProperties properties,
            JsonCodec jsonCodec,
            MessagingMetrics metrics,
            Clock clock) {
        this.outboxRepository = outboxRepository;
        this.notificationPublisher = notificationPublisher;
        this.config = properties.messaging();
        this.jsonCodec = jsonCodec;
        this.metrics = metrics;
        this.clock = clock;
    }

    public void publishDue() {
        Instant now = clock.instant();
        List<OutboxEvent> events =
                outboxRepository.claimPending(now, config.publisherLease(), config.publisherBatchSize());
        for (int index = 0; index < events.size(); index++) {
            OutboxEvent event = events.get(index);
            try {
                publish(event);
                outboxRepository.markPublished(event.id(), clock.instant());
                metrics.outboxPublished();
                log.atDebug()
                        .addKeyValue("outboxEventId", event.id())
                        .addKeyValue("jobId", event.aggregateId())
                        .addKeyValue("attempts", event.attempts())
                        .log("Published job notification");
            } catch (RuntimeException exception) {
                metrics.outboxPublishFailed();
                Instant nextAttemptAt = clock.instant().plus(backoffFor(event.attempts()));
                outboxRepository.markFailed(event.id(), nextAttemptAt, truncate(exception.getMessage()));
                deferRemaining(events, index + 1, nextAttemptAt);
                log.atError()
                        .addKeyValue("outboxEventId", event.id())
                        .addKeyValue("jobId", event.aggregateId())
                        .addKeyValue("attempts", event.attempts())
                        .addKeyValue("retryAt", nextAttemptAt)
                        .log("Unable to publish job notification; outbox row will be retried", exception);
                // Stop this batch so a broker outage does not burn through every row's backoff.
                break;
            }
        }
    }

    void publishSafely() {
        try {
            publishDue();
        } catch (RuntimeException exception) {
            log.atError().log("Unexpected failure in the outbox publisher cycle", exception);
        }
    }

    private void deferRemaining(List<OutboxEvent> events, int fromIndex, Instant nextAttemptAt) {
        for (int index = fromIndex; index < events.size(); index++) {
            OutboxEvent remaining = events.get(index);
            try {
                outboxRepository.markFailed(remaining.id(), nextAttemptAt, "Deferred after an earlier publish failure");
            } catch (RuntimeException exception) {
                log.atWarn()
                        .addKeyValue("outboxEventId", remaining.id())
                        .log("Unable to defer remaining outbox event; publisher lease will release it", exception);
            }
        }
    }

    private void publish(OutboxEvent event) {
        String body = jsonCodec.write(Map.of(
                "eventId", event.id().toString(),
                "jobId", event.aggregateId().toString(),
                "eventType", event.eventType(),
                "occurredAt", event.createdAt().toString()));
        notificationPublisher.publishReady(body, event.id().toString());
    }

    private Duration backoffFor(int attempts) {
        long exponent = Math.min(Math.max(attempts - 1, 0), 10);
        long millis = config.publishInitialBackoff().toMillis() * (1L << exponent);
        return Duration.ofMillis(Math.min(millis, config.publishMaxBackoff().toMillis()));
    }

    private static String truncate(String value) {
        if (value == null) {
            return "publish failed";
        }
        return value.length() <= MAX_ERROR_LENGTH ? value : value.substring(0, MAX_ERROR_LENGTH - 3) + "...";
    }
}
