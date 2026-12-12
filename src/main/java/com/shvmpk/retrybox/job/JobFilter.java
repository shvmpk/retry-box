package com.shvmpk.retrybox.job;

public record JobFilter(String tenantId, JobStatus status, JobType type, int page, int size) {

    public int offset() {
        return page * size;
    }
}
