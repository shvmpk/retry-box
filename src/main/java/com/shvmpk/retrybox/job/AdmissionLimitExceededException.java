package com.shvmpk.retrybox.job;

public class AdmissionLimitExceededException extends RuntimeException {

    public AdmissionLimitExceededException(String tenantId, long pendingJobs, int limit) {
        super("Tenant '" + tenantId + "' has " + pendingJobs + " pending jobs; limit is " + limit);
    }
}
