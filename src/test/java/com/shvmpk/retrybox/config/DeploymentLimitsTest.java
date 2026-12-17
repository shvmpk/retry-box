package com.shvmpk.retrybox.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.shvmpk.retrybox.support.TestProperties;
import org.junit.jupiter.api.Test;

class DeploymentLimitsTest {

    @Test
    void derivesEffectiveLimitsFromConfiguration() {
        DeploymentLimits.Limits limits = new DeploymentLimits(TestProperties.defaults()).current();

        assertThat(limits.maxAttempts()).isEqualTo(20);
        assertThat(limits.maxPayloadBytes()).isEqualTo(65536);
        assertThat(limits.maxPageSize()).isEqualTo(100);
        assertThat(limits.priorityMax()).isEqualTo(1000);
        assertThat(limits.maxPendingPerTenant()).isEqualTo(10000);
        assertThat(limits.supportedPayloadSchemaVersion()).isEqualTo(1);
    }

    @Test
    void normalizesConfiguredTenantsAndUsesFirstAsDefault() {
        RetryBoxProperties.Tenants tenants =
                new RetryBoxProperties.Tenants(java.util.Arrays.asList(" alpha ", "beta", "alpha", ""));

        assertThat(tenants.allowed()).containsExactly("alpha", "beta");
        assertThat(tenants.defaultTenant()).isEqualTo("alpha");
        assertThat(new RetryBoxProperties.Tenants(null).allowed()).isEmpty();
    }
}
