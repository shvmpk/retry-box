package com.shvmpk.retrybox.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shvmpk.retrybox.support.TestProperties;
import org.junit.jupiter.api.Test;

class TenantAccessTest {

    private final TenantAccess access = new TenantAccess(TestProperties.defaults());

    @Test
    void acceptsConfiguredTenantAndTrimsInput() {
        assertThat(access.require(" demo ")).isEqualTo("demo");
    }

    @Test
    void rejectsTenantOutsideAllowlist() {
        assertThatThrownBy(() -> access.require("other"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not enabled for this deployment");
    }

    @Test
    void rejectsMalformedTenant() {
        assertThatThrownBy(() -> access.require("not a tenant"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("letters, digits");
    }
}
