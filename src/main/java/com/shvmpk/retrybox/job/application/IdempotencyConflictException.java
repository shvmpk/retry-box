package com.shvmpk.retrybox.job.application;

public class IdempotencyConflictException extends RuntimeException {

    public IdempotencyConflictException(String tenantId, String idempotencyKey) {
        super("Idempotency key '" + idempotencyKey + "' was already used with a different payload for tenant '"
                + tenantId + "'");
    }
}
