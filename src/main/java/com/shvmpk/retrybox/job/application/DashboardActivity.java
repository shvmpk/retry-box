package com.shvmpk.retrybox.job.application;

import com.shvmpk.retrybox.job.ActivityBucket;
import java.time.Instant;
import java.util.List;

public record DashboardActivity(
        String tenantId, Instant from, Instant to, String bucket, List<ActivityBucket> points) {}
