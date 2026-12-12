package com.shvmpk.retrybox.job;

import java.util.List;

public record JobPage(List<Job> items, long totalElements, int page, int size) {}
