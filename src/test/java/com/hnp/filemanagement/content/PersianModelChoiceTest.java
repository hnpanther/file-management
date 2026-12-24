package com.hnp.filemanagement.content;

import com.hnp.filemanagement.support.TestTika;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Persian model of deploy/tika (roadmap 11.8): start-ocr.sh starts Tika with the model named in .env, and refuses
 * one that is missing, empty, broken or not the published file - with which Tika would start all the same and read
 * every Persian page as Latin noise. Asked with {@code --help}, which Tika answers and ends.
 */
class PersianModelChoiceTest {

    private static final Path DEPLOY = Path.of("deploy", "tika");
    private static final String SYSTEM_MODEL = "/usr/share/tesseract-ocr/5/tessdata/fas.traineddata";

    @Test
    @DisplayName("The standard model needs nothing on the host")
    void standard() {
        assertThat(run("standard", null)).contains("Persian model 'standard'").doesNotContain("NOT STARTED");
    }

    @Test
    @DisplayName("A model of one's own, with no published checksum, is taken once Tesseract loads it")
    void ownModel() {
        byte[] model = TestTika.fileOf(SYSTEM_MODEL);
        assertThat(run("own", model)).contains("Persian model 'own'").doesNotContain("NOT STARTED");
    }

    @Test
    @DisplayName("A name with no model is refused, saying which file is missing")
    void missing() {
        assertThat(run("typo", null)).contains("NOT STARTED").contains("no tessdata/typo/fas.traineddata");
    }

    @Test
    @DisplayName("Another file under a published model's name is refused by its checksum")
    void notThePublishedFile() {
        assertThat(run("best", TestTika.fileOf(SYSTEM_MODEL))).contains("NOT STARTED").contains("not the published file");
    }

    @ParameterizedTest
    @CsvSource({"empty, 0", "broken, 100000"})
    @DisplayName("An empty model or half of one is refused, since Tesseract cannot load it")
    void cannotBeLoaded(String name, int bytes) {
        byte[] part = java.util.Arrays.copyOf(TestTika.fileOf(SYSTEM_MODEL), bytes);
        assertThat(run(name, part)).contains("NOT STARTED").contains("cannot load");
    }

    @Test
    @DisplayName("A name that leaves the models' directory is refused")
    void notADirectoryName() {
        assertThat(run("../etc", null)).contains("NOT STARTED").contains("not the name of a directory");
    }

    private static String run(String model, byte[] file) {
        try (GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse(TestTika.image()))) {
            container.withCopyFileToContainer(MountableFile.forHostPath(DEPLOY.resolve("start-ocr.sh")), "/start-ocr.sh")
                    .withCopyFileToContainer(MountableFile.forHostPath(DEPLOY.resolve("models.sha256")), "/tika-models.sha256")
                    .withEnv("HOME", "/tmp")
                    .withEnv("TIKA_FAS_MODEL", model)
                    .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("bash", "-c",
                            // The end is always 0: the output says whether it started, and a refusal is an answer here.
                            "bash /start-ocr.sh --help 2>&1; exit 0"))
                    .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofMinutes(1)));
            if (file != null) {
                container.withCopyToContainer(Transferable.of(file, 0644), "/tika-models/" + model + "/fas.traineddata");
            }
            container.start();
            return container.getLogs();
        }
    }
}
