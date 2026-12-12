package com.shvmpk.retrybox.job;

public class DuplicateIdempotencyKeyException extends RuntimeException {

    public DuplicateIdempotencyKeyException(Throwable cause) {
        super("Duplicate idempotency key", cause);
    }
}
