package com.shvmpk.retrybox.job.domain;

public enum JobType {
    EMAIL_NOTIFICATION("email-notification"),
    REPORT_GENERATION("report-generation"),
    FILE_PROCESSING("file-processing");

    private final String policyKey;

    JobType(String policyKey) {
        this.policyKey = policyKey;
    }

    /**
     * Stable configuration key used under {@code retrybox.retry.policies}.
     */
    public String policyKey() {
        return policyKey;
    }
}
