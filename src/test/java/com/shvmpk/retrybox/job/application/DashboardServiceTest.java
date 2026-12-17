package com.shvmpk.retrybox.job.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.shvmpk.retrybox.config.DeploymentLimits;
import com.shvmpk.retrybox.job.ActivityBucket;
import com.shvmpk.retrybox.job.DashboardRepository;
import com.shvmpk.retrybox.job.DashboardSnapshot;
import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.platform.TenantAccess;
import com.shvmpk.retrybox.support.TestProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DashboardServiceTest {

    private static final Instant NOW = Instant.parse("2026-05-01T10:30:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Mock
    private DashboardRepository repository;

    private DashboardService service;

    @BeforeEach
    void setUp() {
        service = new DashboardService(
                repository,
                new DeploymentLimits(TestProperties.defaults()),
                new TenantAccess(TestProperties.defaults()),
                CLOCK);
    }

    @Test
    void summarizesInventoryWindowAndDeploymentLimits() {
        Map<JobStatus, Long> counts = new EnumMap<>(JobStatus.class);
        for (JobStatus status : JobStatus.values()) {
            counts.put(status, 0L);
        }
        counts.put(JobStatus.PENDING, 3L);
        counts.put(JobStatus.RUNNING, 2L);
        counts.put(JobStatus.COMPLETED, 7L);
        Instant oldestDue = NOW.minusSeconds(90);
        DashboardSnapshot snapshot = new DashboardSnapshot(counts, oldestDue, 10, 8, 1, 2, 3, 42.5);

        when(repository.snapshot("tenant-a", NOW.minus(Duration.ofHours(24)), NOW))
                .thenReturn(snapshot);

        DashboardSummary summary = service.summary("tenant-a");

        assertThat(summary.tenantId()).isEqualTo("tenant-a");
        assertThat(summary.generatedAt()).isEqualTo(NOW);
        assertThat(summary.statusCounts()).isEqualTo(counts);
        assertThat(summary.oldestDuePendingAt()).isEqualTo(oldestDue);
        assertThat(summary.window().hours()).isEqualTo(24);
        assertThat(summary.window().submitted()).isEqualTo(10);
        assertThat(summary.window().completed()).isEqualTo(8);
        assertThat(summary.window().dead()).isEqualTo(1);
        assertThat(summary.window().cancelled()).isEqualTo(2);
        assertThat(summary.window().retriesScheduled()).isEqualTo(3);
        assertThat(summary.window().averageAttemptDurationMs()).isEqualTo(42.5);
        assertThat(summary.limits().maxAttempts()).isEqualTo(20);
        assertThat(summary.limits().maxPayloadBytes()).isEqualTo(65536);
        assertThat(summary.limits().maxPageSize()).isEqualTo(100);
        assertThat(summary.limits().priorityMax()).isEqualTo(1000);
        assertThat(summary.limits().supportedPayloadSchemaVersion()).isEqualTo(1);
    }

    @Test
    void fillsMissingActivityBucketsWithZeros() {
        Instant from = NOW.minus(Duration.ofHours(6));
        ActivityBucket five = new ActivityBucket(Instant.parse("2026-05-01T05:00:00Z"), 2, 1, 0, 0, 1);
        ActivityBucket ten = new ActivityBucket(Instant.parse("2026-05-01T10:00:00Z"), 1, 0, 0, 0, 0);
        when(repository.activity("tenant-a", from, NOW)).thenReturn(List.of(five, ten));

        DashboardActivity activity = service.activity("tenant-a", 6);

        assertThat(activity.tenantId()).isEqualTo("tenant-a");
        assertThat(activity.from()).isEqualTo(from);
        assertThat(activity.to()).isEqualTo(NOW);
        assertThat(activity.bucket()).isEqualTo("hour");
        assertThat(activity.points()).hasSize(7);
        assertThat(activity.points().get(0).bucketStart()).isEqualTo(Instant.parse("2026-05-01T04:00:00Z"));
        assertThat(activity.points().get(1)).isEqualTo(five);
        assertThat(activity.points().get(2).submitted()).isZero();
        assertThat(activity.points().get(2).completed()).isZero();
        assertThat(activity.points().get(6)).isEqualTo(ten);
    }

    @Test
    void rejectsAnOutOfRangeActivityWindow() {
        assertThatThrownBy(() -> service.activity("tenant-a", 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("between 1 and 168");
        assertThatThrownBy(() -> service.activity("tenant-a", 169))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("between 1 and 168");
    }

    @Test
    void rejectsAnInvalidTenant() {
        assertThatThrownBy(() -> service.summary("not a tenant"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("letters, digits, hyphens, and underscores");
    }
}
