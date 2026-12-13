package com.shvmpk.retrybox.job.domain;

public record LeaseRenewal(boolean renewed, boolean cancellationRequested) {

    public static LeaseRenewal fenced() {
        return new LeaseRenewal(false, false);
    }

    public static LeaseRenewal renewed(boolean cancellationRequested) {
        return new LeaseRenewal(true, cancellationRequested);
    }
}
