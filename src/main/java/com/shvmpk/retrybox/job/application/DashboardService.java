package com.shvmpk.retrybox.job.application;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.job.ActivityBucket;
import com.shvmpk.retrybox.job.DashboardRepository;
import com.shvmpk.retrybox.job.DashboardSnapshot;
import com.shvmpk.retrybox.platform.TenantId;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DashboardService {

    public static final int SUMMARY_WINDOW_HOURS = 24;
    public static final int MAX_ACTIVITY_HOURS = 168;
    public static final int MAX_PRIORITY = 1000;
    public static final String HOUR_BUCKET = "hour";

    private final DashboardRepository repository;
    private final RetryBoxProperties properties;
    private final Clock clock;

    public DashboardService(DashboardRepository repository, RetryBoxProperties properties, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public DashboardSummary summary(String tenantId) {
        String tenant = TenantId.require(tenantId);
        Instant now = clock.instant();
        Instant since = now.minus(Duration.ofHours(SUMMARY_WINDOW_HOURS));
        DashboardSnapshot snapshot = repository.snapshot(tenant, since, now);

        return new DashboardSummary(
                tenant,
                now,
                snapshot.statusCounts(),
                snapshot.oldestDuePendingAt(),
                new DashboardSummary.Window(
                        SUMMARY_WINDOW_HOURS,
                        snapshot.submittedSince(),
                        snapshot.completedSince(),
                        snapshot.deadSince(),
                        snapshot.cancelledSince(),
                        snapshot.retriesScheduledSince(),
                        snapshot.averageAttemptDurationMs()),
                new DashboardSummary.Limits(
                        properties.retry().maxAllowedAttempts(),
                        properties.admission().maxPayloadBytes(),
                        properties.admission().maxPageSize(),
                        MAX_PRIORITY,
                        JobService.SUPPORTED_PAYLOAD_SCHEMA_VERSION));
    }

    @Transactional(readOnly = true)
    public DashboardActivity activity(String tenantId, int hours) {
        String tenant = TenantId.require(tenantId);
        if (hours < 1 || hours > MAX_ACTIVITY_HOURS) {
            throw new IllegalArgumentException("Hours must be between 1 and " + MAX_ACTIVITY_HOURS);
        }

        Instant now = clock.instant();
        Instant from = now.minus(Duration.ofHours(hours));
        List<ActivityBucket> stored = repository.activity(tenant, from, now);
        return new DashboardActivity(tenant, from, now, HOUR_BUCKET, fillMissingBuckets(from, now, stored));
    }

    /**
     * The aggregate query only returns non-empty buckets. Filling the gaps here keeps the chart's
     * time axis continuous without relying on a database-specific generate_series join.
     */
    private static List<ActivityBucket> fillMissingBuckets(Instant from, Instant to, List<ActivityBucket> stored) {
        Map<Instant, ActivityBucket> byStart = new HashMap<>();
        for (ActivityBucket bucket : stored) {
            byStart.put(bucket.bucketStart(), bucket);
        }

        Instant first = from.truncatedTo(ChronoUnit.HOURS);
        Instant last = to.truncatedTo(ChronoUnit.HOURS);
        List<ActivityBucket> points = new ArrayList<>();
        for (Instant start = first; !start.isAfter(last); start = start.plus(1, ChronoUnit.HOURS)) {
            points.add(byStart.getOrDefault(start, new ActivityBucket(start, 0, 0, 0, 0, 0)));
        }
        return points;
    }
}
