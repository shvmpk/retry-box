package com.shvmpk.retrybox.job;

import com.shvmpk.retrybox.job.domain.JobStatus;
import com.shvmpk.retrybox.job.domain.JobType;

public record JobFilter(String tenantId, JobStatus status, JobType type, int page, int size) {

    public int offset() {
        return page * size;
    }
}
