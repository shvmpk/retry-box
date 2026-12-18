package com.shvmpk.retrybox.persistence;

import com.shvmpk.retrybox.maintenance.RetentionRepository;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcRetentionRepository implements RetentionRepository {

    private final JdbcClient jdbc;

    public JdbcRetentionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public int deletePublishedOutboxBefore(Instant cutoff, int batchSize) {
        return jdbc.sql("""
                        WITH expired AS (
                            SELECT id
                            FROM outbox_events
                            WHERE published_at IS NOT NULL
                              AND published_at < :cutoff
                            ORDER BY published_at
                            LIMIT :batchSize
                            FOR UPDATE SKIP LOCKED
                        )
                        DELETE FROM outbox_events event
                        USING expired
                        WHERE event.id = expired.id
                        """)
                .param("cutoff", timestamp(cutoff))
                .param("batchSize", batchSize)
                .update();
    }

    @Override
    @Transactional
    public int deleteTerminalJobEventsBefore(Instant cutoff, int batchSize) {
        return jdbc.sql("""
                        WITH expired AS (
                            SELECT event.id
                            FROM job_events event
                            JOIN jobs job ON job.id = event.job_id
                            WHERE event.occurred_at < :cutoff
                              AND job.status IN ('COMPLETED', 'DEAD', 'CANCELLED')
                              AND job.completed_at < :cutoff
                            ORDER BY event.occurred_at
                            LIMIT :batchSize
                            FOR UPDATE OF event SKIP LOCKED
                        )
                        DELETE FROM job_events event
                        USING expired
                        WHERE event.id = expired.id
                        """)
                .param("cutoff", timestamp(cutoff))
                .param("batchSize", batchSize)
                .update();
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
