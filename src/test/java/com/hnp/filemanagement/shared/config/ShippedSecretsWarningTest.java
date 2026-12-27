package com.hnp.filemanagement.shared.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class ShippedSecretsWarningTest {

    @Test
    @DisplayName("a production of its own is told nothing; the published password and another profile are each named, without a value")
    void whatIsSaid() {
        MockEnvironment own = new MockEnvironment().withProperty("spring.datasource.password", "a-password-of-its-own");
        own.setActiveProfiles("prod");
        assertThat(new ShippedSecretsWarning(own).warnings()).isEmpty();
        MockEnvironment shipped = new MockEnvironment().withProperty("spring.datasource.password", "file_management");
        shipped.setActiveProfiles("local");
        assertThat(new ShippedSecretsWarning(shipped).warnings()).hasSize(2)
                .anyMatch(said -> said.contains("FILEMANAGEMENT_DB_PASSWORD")).anyMatch(said -> said.contains("SPRING_PROFILES_ACTIVE=prod"));
    }
}
