package com.shvmpk.retrybox.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Shared RabbitMQ test infrastructure. The broker is started once per test JVM and reused by every
 * messaging context. The image matches docker compose exactly.
 */
public abstract class RabbitTestSupport extends PostgresTestSupport {

    protected static final RabbitMQContainer RABBIT = new RabbitMQContainer(
                    DockerImageName.parse("rabbitmq:4.4.1-management-alpine"))
            .withAdminUser("retrybox")
            .withAdminPassword("retrybox");

    static {
        RABBIT.start();
    }

    @DynamicPropertySource
    static void rabbitProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.amqp.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.amqp.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.amqp.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.amqp.rabbitmq.password", RABBIT::getAdminPassword);
    }
}
