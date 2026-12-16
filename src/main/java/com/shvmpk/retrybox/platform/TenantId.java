package com.shvmpk.retrybox.platform;

import java.util.regex.Pattern;

/**
 * Validates the tenant header at the API boundary. Tenant identity is a routing and isolation key,
 * not an authentication mechanism; a production gateway must derive it from a verified principal.
 */
public final class TenantId {

    private static final Pattern ALLOWED = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private TenantId() {}

    public static String require(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("Tenant id is required");
        }
        String normalized = tenantId.trim();
        if (!ALLOWED.matcher(normalized).matches()) {
            throw new IllegalArgumentException("Tenant id must contain only letters, digits, hyphens, and underscores");
        }
        return normalized;
    }
}
