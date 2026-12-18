package com.hnp.filemanagement.ims;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Modular-monolith boundary guard ensuring the IMS module stays cleanly decoupled from DMS and
 * Identity internals so it can be extracted into a standalone microservice by replacing only
 * {@code com.hnp.filemanagement.ims.adapter.*}.
 */
class ImsModuleBoundaryTest {

    private static final List<String> FORBIDDEN_PREFIXES = List.of(
            "import com.hnp.filemanagement.file.domain.",
            "import com.hnp.filemanagement.file.persistence.",
            "import com.hnp.filemanagement.folder.domain.",
            "import com.hnp.filemanagement.folder.persistence.",
            "import com.hnp.filemanagement.identity.domain.",
            "import com.hnp.filemanagement.identity.persistence.",
            "import com.hnp.filemanagement.trash.",
            "import com.hnp.filemanagement.storage."
    );

    @Test
    @DisplayName("IMS domain, persistence, and web classes never bypass ims.port to import DMS/Identity internals")
    void imsCoreNeverImportsHostInternalsOutsideAdapter() throws IOException {
        Path imsRoot = Path.of("src/main/java/com/hnp/filemanagement/ims");
        List<String> violations = new ArrayList<>();

        try (Stream<Path> files = Files.walk(imsRoot)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String normalized = p.toString().replace('\\', '/');
                if (normalized.contains("/ims/adapter/")) {
                    continue;
                }
                List<String> lines = Files.readAllLines(p);
                for (int i = 0; i < lines.size(); i++) {
                    String trimmed = lines.get(i).trim();
                    for (String forbidden : FORBIDDEN_PREFIXES) {
                        if (trimmed.startsWith(forbidden)) {
                            violations.add(normalized + ":" + (i + 1) + " -> " + trimmed);
                        }
                    }
                }
            }
        }
        assertThat(violations)
                .as("IMS classes outside ims/adapter must use ims/port interfaces instead of host internals")
                .isEmpty();
    }
}
