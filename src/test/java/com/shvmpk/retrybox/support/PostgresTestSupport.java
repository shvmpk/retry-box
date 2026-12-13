package com.shvmpk.retrybox.support;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Shared PostgreSQL test infrastructure. A single container is started for the test JVM and reused
 * by every context. Tests run against the exact image used by docker compose.
 */
public abstract class PostgresTestSupport {

    private static final int DATABASE_HOST_PORT = findFreePort();

    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
                    DockerImageName.parse("postgres:19-alpine3.25"))
            .withDatabaseName("retrybox")
            .withUsername("retrybox")
            .withPassword("retrybox");

    static {
        // An explicit host binding survives a docker stop/start, unlike Docker's ephemeral mappings,
        // so contexts that keep their original connection settings can recover after a database restart.
        POSTGRES.setPortBindings(List.of(DATABASE_HOST_PORT + ":5432"));
        POSTGRES.start();
    }

    private static int findFreePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    @Autowired
    private JdbcClient jdbcClient;

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "8");
    }

    @BeforeEach
    void resetJobStore() {
        TransientDataAccessException failure = null;
        for (int attempt = 0; attempt < 20; attempt++) {
            try {
                jdbcClient
                        .sql("TRUNCATE TABLE outbox_events, job_events, job_attempts, jobs RESTART IDENTITY")
                        .update();
                return;
            } catch (TransientDataAccessException exception) {
                // Worker-enabled contexts may be claiming or publishing while a test starts. A
                // deadlock aborts only one transaction, so retry after the in-flight work clears.
                failure = exception;
                try {
                    Thread.sleep(100);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while resetting the job store", interrupted);
                }
            }
        }
        throw failure;
    }

    /**
     * Stops the database container without removing it so the mapped port and data directory are
     * preserved for a restart. Tests that use this helper must always restart the database in a
     * {@code finally} block, because the container is shared by every context in the test JVM.
     */
    protected static void stopDatabase() {
        POSTGRES.getDockerClient().stopContainerCmd(POSTGRES.getContainerId()).exec();
    }

    protected static void startDatabase() {
        POSTGRES.getDockerClient().startContainerCmd(POSTGRES.getContainerId()).exec();
        awaitJdbcPort();
    }

    private static void awaitJdbcPort() {
        Duration timeout = Duration.ofSeconds(60);
        long deadline = System.nanoTime() + timeout.toNanos();
        int port = POSTGRES.getMappedPort(5432);
        while (System.nanoTime() < deadline) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(POSTGRES.getHost(), port), 500);
                return;
            } catch (Exception exception) {
                try {
                    Thread.sleep(200);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while waiting for PostgreSQL", interrupted);
                }
            }
        }
        throw new IllegalStateException("PostgreSQL did not accept connections within " + timeout);
    }
}
