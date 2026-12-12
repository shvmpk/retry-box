package com.shvmpk.retrybox.support;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Shared RabbitMQ test infrastructure. The broker is started once per test JVM and reused by every
 * messaging context. The image matches docker compose exactly.
 */
public abstract class RabbitTestSupport extends PostgresTestSupport {

    private static final int AMQP_HOST_PORT = findFreePort();

    protected static final RabbitMQContainer RABBIT = new RabbitMQContainer(
                    DockerImageName.parse("rabbitmq:4.4.1-management-alpine"))
            .withAdminUser("retrybox")
            .withAdminPassword("retrybox");

    static {
        // An explicit host binding survives a docker stop/start, unlike Docker's ephemeral mappings,
        // so contexts that keep their original connection settings can recover after a broker restart.
        RABBIT.setPortBindings(List.of(AMQP_HOST_PORT + ":5672"));
        RABBIT.start();
    }

    @DynamicPropertySource
    static void rabbitProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.amqp.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.amqp.rabbitmq.port", RabbitTestSupport::amqpPort);
        registry.add("spring.amqp.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.amqp.rabbitmq.password", RABBIT::getAdminPassword);
    }

    protected static int amqpPort() {
        return AMQP_HOST_PORT;
    }

    private static int findFreePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    /**
     * Stops the broker process while keeping the container and its mapped ports, which simulates a
     * broker crash without changing the connection details used by running contexts.
     */
    protected static void stopBroker() {
        RABBIT.getDockerClient().stopContainerCmd(RABBIT.getContainerId()).exec();
    }

    protected static void startBroker() {
        RABBIT.getDockerClient().startContainerCmd(RABBIT.getContainerId()).exec();
        awaitAmqpPort();
    }

    private static void awaitAmqpPort() {
        Duration timeout = Duration.ofSeconds(30);
        long deadline = System.nanoTime() + timeout.toNanos();
        int port = amqpPort();
        while (System.nanoTime() < deadline) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(RABBIT.getHost(), port), 500);
                return;
            } catch (Exception exception) {
                try {
                    Thread.sleep(200);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while waiting for RabbitMQ", interrupted);
                }
            }
        }
        throw new IllegalStateException(
                "RabbitMQ did not accept AMQP connections on port " + port + " within " + timeout);
    }
}
