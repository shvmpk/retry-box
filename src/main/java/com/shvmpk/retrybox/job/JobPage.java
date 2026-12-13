package com.shvmpk.retrybox.job;

import com.shvmpk.retrybox.job.domain.Job;
import java.util.List;

public record JobPage(List<Job> items, long totalElements, int page, int size) {}
