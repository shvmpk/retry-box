package com.shvmpk.retrybox.job.application;

import java.util.UUID;

public class JobNotFoundException extends RuntimeException {

    public JobNotFoundException(UUID id) {
        super("Job " + id + " was not found");
    }
}
