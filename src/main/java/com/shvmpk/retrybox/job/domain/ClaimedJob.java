package com.shvmpk.retrybox.job.domain;

import java.util.UUID;

public record ClaimedJob(Job job, UUID attemptId, int attemptNumber) {}
