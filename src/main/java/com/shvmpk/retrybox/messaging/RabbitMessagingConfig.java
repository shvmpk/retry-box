package com.shvmpk.retrybox.messaging;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.config.ContainerCustomizer;
import org.springframework.amqp.rabbitmq.client.listener.RabbitAmqpListenerContainer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ topology and listener tuning for the AMQP 1.0 client.
 *
 * <p>The durable direct exchange and quorum queue carry persistent job-ready notifications. A
 * quorum queue is required for broker-side delayed retry, which keeps transient database failures
 * from turning into a tight redelivery loop. Rejected poison messages are routed to a separate
 * dead-letter exchange so broker-level poison messages never share a name or lifecycle with
 * application-level DEAD jobs.
 */
@Configuration
@ConditionalOnProperty(prefix = "retrybox.messaging", name = "enabled", havingValue = "true")
public class RabbitMessagingConfig {

    public static final String EXCHANGE = "retrybox.jobs";
    public static final String READY_QUEUE = "retrybox.jobs.ready";
    public static final String ROUTING_KEY = "job.ready";
    public static final String DEAD_LETTER_EXCHANGE = "retrybox.jobs.dlx";
    public static final String DEAD_LETTER_QUEUE = "retrybox.jobs.dead";
    public static final String DEAD_LETTER_ROUTING_KEY = "job.dead";

    @Bean
    public DirectExchange jobExchange() {
        return new DirectExchange(EXCHANGE, true, false);
    }

    @Bean
    public Queue jobReadyQueue(RetryBoxProperties properties) {
        return QueueBuilder.durable(READY_QUEUE)
                .quorum()
                .deliveryLimit(properties.messaging().consumerMaxRetries() + 1)
                .deadLetterExchange(DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(DEAD_LETTER_ROUTING_KEY)
                .build();
    }

    @Bean
    public Binding jobReadyBinding(Queue jobReadyQueue, DirectExchange jobExchange) {
        return BindingBuilder.bind(jobReadyQueue).to(jobExchange).with(ROUTING_KEY);
    }

    @Bean
    public DirectExchange jobDeadLetterExchange() {
        return new DirectExchange(DEAD_LETTER_EXCHANGE, true, false);
    }

    @Bean
    public Queue jobDeadLetterQueue() {
        return QueueBuilder.durable(DEAD_LETTER_QUEUE).quorum().build();
    }

    @Bean
    public Binding jobDeadLetterBinding(Queue jobDeadLetterQueue, DirectExchange jobDeadLetterExchange) {
        return BindingBuilder.bind(jobDeadLetterQueue).to(jobDeadLetterExchange).with(DEAD_LETTER_ROUTING_KEY);
    }

    @Bean
    public ContainerCustomizer<RabbitAmqpListenerContainer> jobListenerContainerCustomizer(
            RetryBoxProperties properties) {
        return container -> {
            container.setAutoSettle(false);
            container.setConsumersPerQueue(properties.worker().concurrency());
            // Handlers run synchronously on the consumer lane. One credit per consumer means a busy
            // lane receives no further notifications, so a long-running job cannot prefetch and
            // block messages behind it. Concurrency comes from the consumer count.
            container.setInitialCredits(1);
            container.setGracefulShutdownPeriod(properties.worker().shutdownGrace());
            container.setDefaultRequeue(false);
        };
    }
}
