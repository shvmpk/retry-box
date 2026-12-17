package com.shvmpk.retrybox.platform;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import org.springframework.stereotype.Component;

/**
 * Validates tenant headers against the deployment allowlist. This is configuration-driven tenant
 * routing, not authentication; a production gateway remains responsible for principal identity.
 */
@Component
public class TenantAccess {

    private final RetryBoxProperties properties;

    public TenantAccess(RetryBoxProperties properties) {
        this.properties = properties;
    }

    public String require(String tenantId) {
        String tenant = TenantId.require(tenantId);
        if (!properties.tenants().allowed().contains(tenant)) {
            throw new IllegalArgumentException("Tenant '" + tenant + "' is not enabled for this deployment");
        }
        return tenant;
    }
}
