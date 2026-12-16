package com.shvmpk.retrybox.persistence;

import com.shvmpk.retrybox.job.JobChange;
import com.shvmpk.retrybox.job.JobChangeFeed;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.platform.JsonCodec;
import jakarta.annotation.PreDestroy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Listens for PostgreSQL notifications emitted by the {@code job_events} trigger. The listener is
 * started lazily on the first subscription so worker-only processes never open a second connection.
 * Notifications are best-effort and carry no replay guarantee.
 */
@Component
public class PostgresJobChangeFeed implements JobChangeFeed {

    static final String CHANNEL = "retrybox_job_events";
    private static final long INITIAL_BACKOFF_MS = 1_000;
    private static final long MAX_BACKOFF_MS = 30_000;
    private static final int NOTIFICATION_WAIT_MS = 1_000;

    private static final Logger log = LoggerFactory.getLogger(PostgresJobChangeFeed.class);

    private final DataSource dataSource;
    private final JsonCodec jsonCodec;

    private volatile Consumer<JobChange> listener;
    private volatile Connection connection;
    private volatile Thread listenerThread;
    private volatile boolean closed;
    private final AtomicBoolean listening = new AtomicBoolean();

    public PostgresJobChangeFeed(DataSource dataSource, JsonCodec jsonCodec) {
        this.dataSource = dataSource;
        this.jsonCodec = jsonCodec;
    }

    @Override
    public synchronized void subscribe(Consumer<JobChange> listener) {
        if (closed) {
            throw new IllegalStateException("The job change feed is closed");
        }
        this.listener = Objects.requireNonNull(listener, "listener");
        if (listenerThread != null) {
            return;
        }
        listenerThread = Thread.ofVirtual().name("retrybox-job-change-feed").start(this::listenLoop);
    }

    private void listenLoop() {
        long backoffMs = INITIAL_BACKOFF_MS;
        while (!closed) {
            try (Connection current = dataSource.getConnection()) {
                connection = current;
                current.setAutoCommit(true);
                try (Statement statement = current.createStatement()) {
                    statement.execute("LISTEN " + CHANNEL);
                }
                listening.set(true);
                log.info("Listening for job changes on PostgreSQL channel {}", CHANNEL);
                backoffMs = INITIAL_BACKOFF_MS;

                PGConnection postgres = current.unwrap(PGConnection.class);
                while (!closed) {
                    PGNotification[] notifications = postgres.getNotifications(NOTIFICATION_WAIT_MS);
                    if (notifications != null) {
                        for (PGNotification notification : notifications) {
                            dispatch(notification.getParameter());
                        }
                    }
                }
            } catch (SQLException exception) {
                if (!closed) {
                    log.warn("Job change feed disconnected ({}); retrying in {} ms", exception.getMessage(), backoffMs);
                    log.debug("Job change feed failure", exception);
                }
            } finally {
                connection = null;
                listening.set(false);
            }

            if (!closed) {
                sleep(backoffMs);
                backoffMs = Math.min(backoffMs * 2, MAX_BACKOFF_MS);
            }
        }
    }

    private void dispatch(String payload) {
        Consumer<JobChange> current = listener;
        if (current == null) {
            return;
        }
        try {
            current.accept(parse(payload));
        } catch (RuntimeException exception) {
            log.warn("Discarding an invalid job change notification: {}", exception.getMessage());
        }
    }

    private JobChange parse(String payload) {
        JsonNode node = jsonCodec.readTree(payload);
        String occurredAt = requiredText(node, "occurredAt");
        return new JobChange(
                node.get("eventId").asLong(),
                requiredText(node, "tenantId"),
                UUID.fromString(requiredText(node, "jobId")),
                requiredText(node, "eventType"),
                status(node, "previousState"),
                status(node, "newState"),
                OffsetDateTime.parse(occurredAt).toInstant());
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Missing notification field " + field);
        }
        return value.asText();
    }

    private static JobStatus status(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : JobStatus.valueOf(value.asText());
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    /** Visible for operational checks and integration tests. */
    public boolean isListening() {
        return listening.get();
    }

    @Override
    @PreDestroy
    public void close() {
        closed = true;
        Connection current = connection;
        if (current != null) {
            try {
                current.close();
            } catch (SQLException exception) {
                log.debug("Unable to close the job change feed connection", exception);
            }
        }
        Thread thread = listenerThread;
        if (thread != null) {
            try {
                thread.join(5_000);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
