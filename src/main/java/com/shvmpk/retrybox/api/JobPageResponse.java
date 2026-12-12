package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.job.JobPage;
import com.shvmpk.retrybox.platform.JsonCodec;
import java.util.List;

public record JobPageResponse(List<JobResponse> items, long totalElements, int page, int size) {

    public static JobPageResponse from(JobPage page, JsonCodec jsonCodec) {
        List<JobResponse> items = page.items().stream()
                .map(job -> JobResponse.from(job, jsonCodec))
                .toList();
        return new JobPageResponse(items, page.totalElements(), page.page(), page.size());
    }
}
