package com.shvmpk.retrybox.api;

public final class ApiHeaders {

    public static final String TENANT_ID = "X-Tenant-Id";
    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String IDEMPOTENCY_REPLAYED = "Idempotency-Replayed";

    private ApiHeaders() {}
}
