package com.shvmpk.retrybox.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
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

    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
                    DockerImageName.parse("postgres:19-alpine3.25"))
            .withDatabaseName("retrybox")
            .withUsername("retrybox")
            .withPassword("retrybox");

    static {
        POSTGRES.start();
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
        jdbcClient
                .sql("TRUNCATE TABLE outbox_events, job_events, job_attempts, jobs RESTART IDENTITY")
                .update();
    }
}
