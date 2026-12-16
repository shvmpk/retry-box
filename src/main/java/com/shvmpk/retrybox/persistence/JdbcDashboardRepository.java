package com.shvmpk.retrybox.persistence;

import com.shvmpk.retrybox.job.ActivityBucket;
import com.shvmpk.retrybox.job.DashboardRepository;
import com.shvmpk.retrybox.job.DashboardSnapshot;
import com.shvmpk.retrybox.job.domain.JobEventType;
import com.shvmpk.retrybox.job.domain.JobStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcDashboardRepository implements DashboardRepository {

    private final JdbcClient jdbc;

    public JdbcDashboardRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public DashboardSnapshot snapshot(String tenantId, Instant since, Instant now) {
        Map<JobStatus, Long> statusCounts = new EnumMap<>(JobStatus.class);
        for (JobStatus status : JobStatus.values()) {
            statusCounts.put(status, 0L);
        }
        jdbc.sql("SELECT status, count(*) AS job_count FROM jobs WHERE tenant_id = :tenantId GROUP BY status")
                .param("tenantId", tenantId)
                .query((rs, rowNum) ->
                        new StatusCount(JobStatus.valueOf(rs.getString("status")), rs.getLong("job_count")))
                .list()
                .forEach(count -> statusCounts.put(count.status(), count.count()));

        Optional<Instant> oldestDuePendingAt = jdbc
                .sql("""
                        SELECT min(next_execution_at) AS due_at
                        FROM jobs
                        WHERE tenant_id = :tenantId
                          AND status = 'PENDING'
                          AND next_execution_at <= :now
                        """)
                .param("tenantId", tenantId)
                .param("now", timestamp(now))
                .query((rs, rowNum) -> instant(rs, "due_at"))
                .list()
                .stream()
                .filter(value -> value != null)
                .findFirst();

        WindowCounts window = jdbc.sql("""
                        SELECT
                            count(*) FILTER (WHERE e.event_type = :submittedEvent) AS submitted,
                            count(*) FILTER (WHERE e.event_type = :completedEvent) AS completed,
                            count(*) FILTER (WHERE e.event_type = :deadEvent) AS dead,
                            count(*) FILTER (WHERE e.event_type = :cancelledEvent) AS cancelled,
                            count(*) FILTER (WHERE e.event_type = :retriesEvent) AS retries_scheduled
                        FROM job_events e
                        JOIN jobs j ON j.id = e.job_id
                        WHERE j.tenant_id = :tenantId
                          AND e.occurred_at >= :since
                          AND e.occurred_at < :now
                        """)
                .param("tenantId", tenantId)
                .param("since", timestamp(since))
                .param("now", timestamp(now))
                .param("submittedEvent", JobEventType.SUBMITTED.name())
                .param("completedEvent", JobEventType.COMPLETED.name())
                .param("deadEvent", JobEventType.DEAD.name())
                .param("cancelledEvent", JobEventType.CANCELLED.name())
                .param("retriesEvent", JobEventType.RETRY_SCHEDULED.name())
                .query((rs, rowNum) -> new WindowCounts(
                        rs.getLong("submitted"),
                        rs.getLong("completed"),
                        rs.getLong("dead"),
                        rs.getLong("cancelled"),
                        rs.getLong("retries_scheduled")))
                .single();

        Double averageAttemptDurationMs = jdbc.sql("""
                        SELECT CAST(avg(a.duration_ms) AS double precision) AS average_ms
                        FROM job_attempts a
                        JOIN jobs j ON j.id = a.job_id
                        WHERE j.tenant_id = :tenantId
                          AND a.finished_at >= :since
                          AND a.finished_at < :now
                          AND a.duration_ms IS NOT NULL
                        """)
                .param("tenantId", tenantId)
                .param("since", timestamp(since))
                .param("now", timestamp(now))
                .query((rs, rowNum) -> rs.getObject("average_ms", Double.class))
                .optional()
                .orElse(null);

        return new DashboardSnapshot(
                statusCounts,
                oldestDuePendingAt.orElse(null),
                window.submitted(),
                window.completed(),
                window.dead(),
                window.cancelled(),
                window.retriesScheduled(),
                averageAttemptDurationMs);
    }

    @Override
    public List<ActivityBucket> activity(String tenantId, Instant from, Instant to) {
        return jdbc.sql("""
                        SELECT
                            date_bin(interval '1 hour', e.occurred_at, TIMESTAMPTZ '2000-01-01 00:00:00+00') AS bucket_start,
                            count(*) FILTER (WHERE e.event_type = :submittedEvent) AS submitted,
                            count(*) FILTER (WHERE e.event_type = :completedEvent) AS completed,
                            count(*) FILTER (WHERE e.event_type = :deadEvent) AS dead,
                            count(*) FILTER (WHERE e.event_type = :cancelledEvent) AS cancelled,
                            count(*) FILTER (WHERE e.event_type = :retriesEvent) AS retries_scheduled
                        FROM job_events e
                        JOIN jobs j ON j.id = e.job_id
                        WHERE j.tenant_id = :tenantId
                          AND e.occurred_at >= :from
                          AND e.occurred_at < :to
                        GROUP BY bucket_start
                        ORDER BY bucket_start
                        """)
                .param("tenantId", tenantId)
                .param("from", timestamp(from))
                .param("to", timestamp(to))
                .param("submittedEvent", JobEventType.SUBMITTED.name())
                .param("completedEvent", JobEventType.COMPLETED.name())
                .param("deadEvent", JobEventType.DEAD.name())
                .param("cancelledEvent", JobEventType.CANCELLED.name())
                .param("retriesEvent", JobEventType.RETRY_SCHEDULED.name())
                .query((rs, rowNum) -> new ActivityBucket(
                        instant(rs, "bucket_start"),
                        rs.getLong("submitted"),
                        rs.getLong("completed"),
                        rs.getLong("dead"),
                        rs.getLong("cancelled"),
                        rs.getLong("retries_scheduled")))
                .list();
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private record StatusCount(JobStatus status, long count) {}

    private record WindowCounts(long submitted, long completed, long dead, long cancelled, long retriesScheduled) {}
}
