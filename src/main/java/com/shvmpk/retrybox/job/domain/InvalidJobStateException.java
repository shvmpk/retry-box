package com.shvmpk.retrybox.job.domain;

public class InvalidJobStateException extends RuntimeException {

    private final JobStatus currentStatus;
    private final JobStatus requestedStatus;

    public InvalidJobStateException(JobStatus currentStatus, JobStatus requestedStatus) {
        super("Job transition from " + currentStatus + " to " + requestedStatus + " is not allowed");
        this.currentStatus = currentStatus;
        this.requestedStatus = requestedStatus;
    }

    public InvalidJobStateException(String message) {
        super(message);
        this.currentStatus = null;
        this.requestedStatus = null;
    }

    public JobStatus currentStatus() {
        return currentStatus;
    }

    public JobStatus requestedStatus() {
        return requestedStatus;
    }
}
