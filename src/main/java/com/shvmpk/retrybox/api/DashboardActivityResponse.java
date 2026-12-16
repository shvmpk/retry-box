package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.job.ActivityBucket;
import com.shvmpk.retrybox.job.application.DashboardActivity;
import java.time.Instant;
import java.util.List;

public record DashboardActivityResponse(
        String tenantId, Instant from, Instant to, String bucket, List<ActivityPointResponse> points) {

    public static DashboardActivityResponse from(DashboardActivity activity) {
        return new DashboardActivityResponse(
                activity.tenantId(),
                activity.from(),
                activity.to(),
                activity.bucket(),
                activity.points().stream().map(ActivityPointResponse::from).toList());
    }

    public record ActivityPointResponse(
            Instant bucketStart, long submitted, long completed, long dead, long cancelled, long retriesScheduled) {

        static ActivityPointResponse from(ActivityBucket bucket) {
            return new ActivityPointResponse(
                    bucket.bucketStart(),
                    bucket.submitted(),
                    bucket.completed(),
                    bucket.dead(),
                    bucket.cancelled(),
                    bucket.retriesScheduled());
        }
    }
}
