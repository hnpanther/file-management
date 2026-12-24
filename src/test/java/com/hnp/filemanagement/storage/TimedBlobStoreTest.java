package com.hnp.filemanagement.storage;

import com.hnp.filemanagement.shared.config.FileManagementProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The timed store does what the store does, and says how long each thing took and whether it went well. */
class TimedBlobStoreTest {

    @Test
    @DisplayName("each operation is passed on and timed, by backend and outcome; a failure is the store's own")
    void timed(@TempDir Path root) {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        BlobStore store = new TimedBlobStore(new FilesystemBlobStore(FileManagementProperties.defaults(root.toString())), "filesystem", registry);
        StorageKey key = StorageKey.of("files/a/b.txt");
        assertThat(store.put(key, new ByteArrayInputStream(new byte[]{1, 2, 3})).sizeBytes()).isEqualTo(3);
        assertThat(store.exists(key)).isTrue();
        assertThat(store.open(key).exists()).isTrue();
        store.delete(key);
        assertThatThrownBy(() -> store.open(key)).isInstanceOf(com.hnp.filemanagement.shared.exception.ResourceNotFoundException.class);
        assertThatThrownBy(() -> store.deleteDirectory("files/none")).isInstanceOf(RuntimeException.class);

        for (String[] each : new String[][]{{"put", "success"}, {"exists", "success"}, {"open", "success"}, {"delete", "success"},
                {"open", "error"}, {"deleteDirectory", "error"}}) {
            assertThat(registry.get(TimedBlobStore.OPERATIONS).tag("operation", each[0]).tag("outcome", each[1])
                    .tag("backend", "filesystem").timer().count()).as(each[0] + " " + each[1]).isEqualTo(1);
        }
    }
}
