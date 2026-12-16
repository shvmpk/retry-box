package com.shvmpk.retrybox.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class TenantIdTest {

    @Test
    void acceptsAndTrimsAValidTenant() {
        assertThat(TenantId.require(" tenant-a_1 ")).isEqualTo("tenant-a_1");
    }

    @Test
    void rejectsBlankTenants() {
        assertThatThrownBy(() -> TenantId.require("  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("required");
    }

    @Test
    void rejectsCharactersOutsideTheTenantAlphabet() {
        assertThatThrownBy(() -> TenantId.require("tenant/a"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("letters, digits, hyphens, and underscores");
    }

    @Test
    void rejectsTenantsLongerThan64Characters() {
        assertThatThrownBy(() -> TenantId.require("a".repeat(65))).isInstanceOf(IllegalArgumentException.class);
    }
}
