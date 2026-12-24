package com.hnp.filemanagement.support;

import com.github.dockerjava.api.DockerClient;
import org.testcontainers.DockerClientFactory;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/**
 * Serialises Testcontainers' initial Docker daemon discovery across Surefire's forked JVMs.
 *
 * <p>On Windows, Testcontainers probes {@code //./pipe/docker_engine} with {@link File#exists()}
 * before entering its ping retry loop, and permanently sets {@code FAIL_FAST_ALWAYS} for the whole
 * JVM if that single check returns {@code false}. When two Surefire forks start at the same instant
 * - especially while Docker Desktop is waking from idle or Resource Saver mode - the first fork
 * occupies the initial pipe instance, Windows answers {@code ERROR_PIPE_BUSY}
 * ({@code File.exists() == false}) to the second, and every container-backed test assigned to the
 * second fork fails without running. Holding an inter-process file lock until the first fork's
 * client has connected lets Docker wake once and keeps concurrent pipe probes apart.
 */
public final class TestDocker {

    private static final Path LOCK_FILE = Path.of("target", "testcontainers-init.lock");
    private static final File WINDOWS_DOCKER_PIPE = new File("//./pipe/docker_engine");
    private static final boolean WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT).contains("win");

    private static volatile boolean initialized;

    private TestDocker() {
    }

    /** Connects this JVM's Testcontainers {@link DockerClient}, serialised across sibling forks. */
    public static DockerClient client() {
        if (initialized) {
            return DockerClientFactory.instance().client();
        }
        synchronized (TestDocker.class) {
            if (initialized) {
                return DockerClientFactory.instance().client();
            }
            DockerClient client = connectExclusively();
            initialized = true;
            return client;
        }
    }

    private static DockerClient connectExclusively() {
        try {
            Files.createDirectories(LOCK_FILE.getParent());
            try (FileChannel channel = FileChannel.open(LOCK_FILE,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                awaitWindowsNamedPipeIfBusy();
                return DockerClientFactory.instance().client();
            }
        } catch (IOException e) {
            return DockerClientFactory.instance().client();
        }
    }

    private static void awaitWindowsNamedPipeIfBusy() {
        if (!WINDOWS || System.getenv("DOCKER_HOST") != null) {
            return;
        }
        for (int attempt = 0; attempt < 30 && !WINDOWS_DOCKER_PIPE.exists(); attempt++) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
