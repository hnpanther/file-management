package com.hnp.filemanagement.doccontrol;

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
 * Modular-monolith boundary guard ensuring Document Control stays cleanly decoupled from DMS and
 * Identity internals (extractable by replacing only {@code doccontrol.adapter.*}) and that the
 * standalone {@code wordtemplate} module never depends on Document Control's feature guard or
 * controlled document internals.
 */
class DocControlModuleBoundaryTest {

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

    private static final List<String> FORBIDDEN_WORD_TEMPLATE_PREFIXES = List.of(
            "import com.hnp.filemanagement.doccontrol.DocControlFeatureGuard",
            "import com.hnp.filemanagement.doccontrol.document."
    );

    @Test
    @DisplayName("Document Control domain, persistence, and web classes never bypass doccontrol.port outside adapter")
    void docControlCoreNeverImportsHostInternalsOutsideAdapter() throws IOException {
        Path root = Path.of("src/main/java/com/hnp/filemanagement/doccontrol");
        List<String> violations = new ArrayList<>();

        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String normalized = p.toString().replace('\\', '/');
                if (normalized.contains("/doccontrol/adapter/")) {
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
                .as("Document Control classes outside doccontrol/adapter must use doccontrol/port interfaces")
                .isEmpty();
    }

    @Test
    @DisplayName("Word Templates module never depends on DocControlFeatureGuard or controlled document internals")
    void wordTemplateNeverDependsOnDocControlDocumentOrFeatureGuard() throws IOException {
        Path root = Path.of("src/main/java/com/hnp/filemanagement/wordtemplate");
        List<String> violations = new ArrayList<>();

        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String normalized = p.toString().replace('\\', '/');
                List<String> lines = Files.readAllLines(p);
                for (int i = 0; i < lines.size(); i++) {
                    String trimmed = lines.get(i).trim();
                    for (String forbidden : FORBIDDEN_WORD_TEMPLATE_PREFIXES) {
                        if (trimmed.startsWith(forbidden)) {
                            violations.add(normalized + ":" + (i + 1) + " -> " + trimmed);
                        }
                    }
                }
            }
        }
        assertThat(violations)
                .as("Word Templates must stay independent of Document Control feature guard and document internals")
                .isEmpty();
    }
}
