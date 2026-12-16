package com.shvmpk.retrybox.job;

import java.time.Instant;

/**
 * One hourly activity bucket derived from the append-only lifecycle event trail. Keeping the bucket
 * empty rather than skipping it lets the dashboard render a continuous timeline.
 */
public record ActivityBucket(
        Instant bucketStart, long submitted, long completed, long dead, long cancelled, long retriesScheduled) {}
