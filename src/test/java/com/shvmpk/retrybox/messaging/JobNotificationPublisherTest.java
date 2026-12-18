package com.shvmpk.retrybox.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.support.TestProperties;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbitmq.client.RabbitAmqpTemplate;

@ExtendWith(MockitoExtension.class)
class JobNotificationPublisherTest {

    private static final String BODY = "{\"jobId\":\"8d7c5f6e-1d4a-4f1e-b3a2-1a2b3c4d5e6f\"}";
    private static final String MESSAGE_ID = "66fb3f0a-0f1e-4d6c-9d7f-2d3a4b5c6d7e";

    @Mock
    private RabbitAmqpTemplate rabbitTemplate;

    @Mock
    private CompletableFuture<Boolean> settlement;

    private JobNotificationPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new JobNotificationPublisher(rabbitTemplate, TestProperties.defaults());
    }

    @Test
    void publishesPersistentJsonMessageAndWaitsForSettlement() throws Exception {
        when(rabbitTemplate.convertAndSend(
                        eq(RabbitMessagingConfig.EXCHANGE),
                        eq(RabbitMessagingConfig.ROUTING_KEY),
                        eq(BODY),
                        any(MessagePostProcessor.class)))
                .thenReturn(settlement);
        when(settlement.get(anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);

        publisher.publishReady(BODY, MESSAGE_ID);

        ArgumentCaptor<MessagePostProcessor> processor = ArgumentCaptor.forClass(MessagePostProcessor.class);
        verify(rabbitTemplate)
                .convertAndSend(
                        eq(RabbitMessagingConfig.EXCHANGE),
                        eq(RabbitMessagingConfig.ROUTING_KEY),
                        eq(BODY),
                        processor.capture());

        Message message = new Message(BODY.getBytes(), new MessageProperties());
        processor.getValue().postProcessMessage(message);
        assertThat(message.getMessageProperties().getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(message.getMessageProperties().getContentType()).isEqualTo(MessageProperties.CONTENT_TYPE_JSON);
        assertThat(message.getMessageProperties().getContentEncoding()).isEqualTo("UTF-8");
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo(MESSAGE_ID);
        verify(settlement).get(5000, TimeUnit.MILLISECONDS);
    }

    @Test
    void rejectsNegativeBrokerSettlement() throws Exception {
        when(rabbitTemplate.convertAndSend(any(), any(), any(), any())).thenReturn(settlement);
        when(settlement.get(anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(false);

        assertThatThrownBy(() -> publisher.publishReady(BODY, MESSAGE_ID))
                .isInstanceOf(AmqpException.class)
                .hasMessageContaining("did not accept message");
    }

    @Test
    void rejectsFailedBrokerSettlement() throws Exception {
        when(rabbitTemplate.convertAndSend(any(), any(), any(), any())).thenReturn(settlement);
        when(settlement.get(anyLong(), eq(TimeUnit.MILLISECONDS)))
                .thenThrow(new ExecutionException(new IllegalStateException("channel closed")));

        assertThatThrownBy(() -> publisher.publishReady(BODY, MESSAGE_ID))
                .isInstanceOf(AmqpException.class)
                .hasMessageContaining("Broker settlement failed")
                .hasCauseInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsTimedOutBrokerSettlement() throws Exception {
        RetryBoxProperties defaults = TestProperties.defaults();
        RetryBoxProperties.Messaging messaging = defaults.messaging();
        RetryBoxProperties properties = new RetryBoxProperties(
                defaults.worker(),
                defaults.retry(),
                defaults.admission(),
                defaults.tenants(),
                defaults.recovery(),
                new RetryBoxProperties.Messaging(
                        messaging.enabled(),
                        messaging.outboxPollInterval(),
                        messaging.publisherBatchSize(),
                        messaging.publisherLease(),
                        Duration.ofMillis(100),
                        messaging.publishInitialBackoff(),
                        messaging.publishMaxBackoff(),
                        messaging.consumerRetryDelay(),
                        messaging.consumerMaxRetries()),
                defaults.demo(),
                defaults.status(),
                defaults.retention());
        publisher = new JobNotificationPublisher(rabbitTemplate, properties);

        when(rabbitTemplate.convertAndSend(any(), any(), any(), any())).thenReturn(settlement);
        when(settlement.get(anyLong(), eq(TimeUnit.MILLISECONDS))).thenThrow(new TimeoutException());

        assertThatThrownBy(() -> publisher.publishReady(BODY, MESSAGE_ID))
                .isInstanceOf(AmqpException.class)
                .hasMessageContaining("Timed out waiting for broker settlement");
    }

    @Test
    void restoresInterruptFlagWhenSettlementWaitIsInterrupted() throws Exception {
        when(rabbitTemplate.convertAndSend(any(), any(), any(), any())).thenReturn(settlement);
        when(settlement.get(anyLong(), eq(TimeUnit.MILLISECONDS))).thenThrow(new InterruptedException("shutdown"));

        try {
            assertThatThrownBy(() -> publisher.publishReady(BODY, MESSAGE_ID))
                    .isInstanceOf(AmqpException.class)
                    .hasMessageContaining("Interrupted while waiting for broker settlement");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }
}
