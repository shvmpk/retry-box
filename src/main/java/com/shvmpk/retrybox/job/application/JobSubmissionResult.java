package com.shvmpk.retrybox.job.application;

import com.shvmpk.retrybox.job.domain.Job;

public record JobSubmissionResult(Job job, boolean replay) {}
