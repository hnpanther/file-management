package com.hnp.filemanagement.shared.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Configuration contract tests for shipped defaults, production deployment templates, logging
 * defaults, and backup/recovery guidance (issues 184, 189, 197).
 */
class ProductionConfigContractTest {

    @Test
    @DisplayName("application.properties defaults folder access to enabled and application logging to info")
    void applicationPropertiesShipSafeDefaults() throws IOException {
        String props = read("src/main/resources/application.properties");

        assertThat(props).contains("filemanagement.folder-access.enabled=${FILEMANAGEMENT_FOLDER_ACCESS_ENABLED:true}");
        assertThat(props).contains("filemanagement.log.level=${FILEMANAGEMENT_LOG_LEVEL:info}");
    }

    @Test
    @DisplayName("logback-spring.xml reads filemanagement.log.level defaulting to info rather than hardcoding debug")
    void logbackDefaultsToInfo() throws IOException {
        String logback = read("src/main/resources/logback-spring.xml");

        assertThat(logback)
                .contains("source=\"filemanagement.log.level\" defaultValue=\"info\"")
                .contains("<logger name=\"com.hnp.filemanagement\" level=\"${APP_LOG_LEVEL}\"/>")
                .doesNotContain("<logger name=\"com.hnp.filemanagement\" level=\"debug\"/>");
    }

    @Test
    @DisplayName("deploy/app/.env.example agrees on prod profile and enabled folder access")
    void dockerEnvExampleEnforcesProductionDefaults() throws IOException {
        String env = read("deploy/app/.env.example");

        assertThat(env)
                .contains("SPRING_PROFILES_ACTIVE=prod")
                .contains("FILEMANAGEMENT_FOLDER_ACCESS_ENABLED=true")
                .doesNotContain("FILEMANAGEMENT_FOLDER_ACCESS_ENABLED=false");
    }

    @Test
    @DisplayName("docs/deployment.md production service templates (systemd and WinSW) agree on prod and enabled folder access")
    void deploymentSamplesEnforceProductionDefaults() throws IOException {
        String deployment = read("docs/deployment.md");

        String systemdBlock = extractBetween(deployment, "# /etc/file-management.env  — chmod 640", "```");
        assertThat(systemdBlock)
                .contains("SPRING_PROFILES_ACTIVE=prod")
                .contains("FILEMANAGEMENT_FOLDER_ACCESS_ENABLED=true")
                .doesNotContain("FILEMANAGEMENT_FOLDER_ACCESS_ENABLED=false");

        String winswBlock = extractBetween(deployment, "<env name=\"SPRING_PROFILES_ACTIVE\" value=\"prod\"/>", "<startmode>Automatic</startmode>");
        assertThat(winswBlock)
                .contains("<env name=\"FILEMANAGEMENT_FOLDER_ACCESS_ENABLED\" value=\"true\"/>")
                .doesNotContain("<env name=\"FILEMANAGEMENT_FOLDER_ACCESS_ENABLED\" value=\"false\"/>");
    }

    @Test
    @DisplayName("docs/backup.md accurately describes master encryption key scope and StorageSweeper journal behavior")
    void backupDocMatchesMasterKeyAndSweeperBehavior() throws IOException {
        String backup = read("docs/backup.md");

        assertThat(backup)
                .contains("even when the S3-compatible API")
                .contains("otp_setting")
                .contains("file_storage_write")
                .doesNotContain("`StorageSweeper` deletes unreferenced objects under the application's prefix.")
                .doesNotContain("`StorageSweeper` would delete production objects that do not exist in an older dump.");
    }

    private static String read(String relativePath) throws IOException {
        return Files.readString(Path.of(relativePath), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String extractBetween(String content, String startMarker, String endMarker) {
        int start = content.indexOf(startMarker);
        assertThat(start).as("start marker present: " + startMarker).isNotNegative();
        int end = content.indexOf(endMarker, start + startMarker.length());
        assertThat(end).as("end marker present: " + endMarker).isGreaterThan(start);
        return content.substring(start, end);
    }
}
