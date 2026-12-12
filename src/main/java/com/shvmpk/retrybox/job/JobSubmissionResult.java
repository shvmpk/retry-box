package com.shvmpk.retrybox.job;

public record JobSubmissionResult(Job job, boolean replay) {}
