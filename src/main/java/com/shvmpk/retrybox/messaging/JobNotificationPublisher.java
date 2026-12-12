package com.shvmpk.retrybox.messaging;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbitmq.client.RabbitAmqpTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Publishes job-ready notifications and waits for the broker to accept them.
 *
 * <p>Acceptance is the boundary between "the broker owns the message" and "the database can forget
 * about it". A timeout or negative settlement is treated as a failure; callers keep the durable
 * record and retry or redeliver.
 */
@Component
@ConditionalOnProperty(prefix = "retrybox.messaging", name = "enabled", havingValue = "true")
public class JobNotificationPublisher {

    private final RabbitAmqpTemplate rabbitTemplate;
    private final RetryBoxProperties.Messaging config;

    public JobNotificationPublisher(RabbitAmqpTemplate rabbitTemplate, RetryBoxProperties properties) {
        this.rabbitTemplate = rabbitTemplate;
        this.config = properties.messaging();
    }

    public void publishReady(String body, String messageId) {
        CompletableFuture<Boolean> settlement = rabbitTemplate.convertAndSend(
                RabbitMessagingConfig.EXCHANGE, RabbitMessagingConfig.ROUTING_KEY, body, message -> {
                    MessageProperties properties = message.getMessageProperties();
                    properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                    properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
                    properties.setContentEncoding(StandardCharsets.UTF_8.name());
                    properties.setMessageId(messageId);
                    return message;
                });
        awaitSettlement(settlement, messageId);
    }

    private void awaitSettlement(CompletableFuture<Boolean> settlement, String messageId) {
        try {
            Boolean accepted = settlement.get(config.publishConfirmTimeout().toMillis(), TimeUnit.MILLISECONDS);
            if (!Boolean.TRUE.equals(accepted)) {
                throw new AmqpException("Broker did not accept message " + messageId);
            }
        } catch (TimeoutException exception) {
            throw new AmqpException("Timed out waiting for broker settlement of " + messageId, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AmqpException("Interrupted while waiting for broker settlement of " + messageId, exception);
        } catch (ExecutionException exception) {
            throw new AmqpException("Broker settlement failed for " + messageId, exception.getCause());
        }
    }
}
