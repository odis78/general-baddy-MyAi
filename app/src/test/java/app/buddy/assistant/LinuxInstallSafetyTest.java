package app.buddy.assistant;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

import org.junit.Test;

public final class LinuxInstallSafetyTest {
    @Test
    public void successfulPublicationKeepsPreviousRootAsRollbackCopy() throws Exception {
        Path temp = Files.createTempDirectory("buddy-alpine-publish");
        try {
            File root = temp.resolve("alpine").toFile();
            File staging = temp.resolve("alpine.partial").toFile();
            write(new File(root, "etc/alpine-release"), "3.24.2");
            write(new File(root, "previous-data.txt"), "preserve-me");
            write(new File(staging, "etc/alpine-release"), "3.24.2");
            write(new File(staging, "new-data.txt"), "new-root");

            File backup = Linux.publishStagedRoot(root, staging);

            assertNotNull("previous root backup was not retained", backup);
            assertTrue(new File(root, "new-data.txt").isFile());
            assertFalse(new File(root, "previous-data.txt").exists());
            assertTrue(new File(backup, "previous-data.txt").isFile());
            assertFalse(staging.exists());
        } finally {
            deleteTree(temp);
        }
    }

    @Test
    public void invalidStagedRootRestoresPreviousRootWithoutDataLoss() throws Exception {
        Path temp = Files.createTempDirectory("buddy-alpine-rollback");
        try {
            File root = temp.resolve("alpine").toFile();
            File staging = temp.resolve("alpine.partial").toFile();
            write(new File(root, "etc/alpine-release"), "3.24.2");
            write(new File(root, "previous-data.txt"), "preserve-me");
            write(new File(staging, "new-data.txt"), "invalid-root");

            try {
                Linux.publishStagedRoot(root, staging);
                fail("invalid staged root was published");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("failed its post-install validation"));
            }

            assertTrue("previous root was not restored", new File(root, "previous-data.txt").isFile());
            assertTrue("previous Alpine marker was not restored", new File(root, "etc/alpine-release").isFile());
            assertFalse("invalid staged root remained active", new File(root, "new-data.txt").exists());
        } finally {
            deleteTree(temp);
        }
    }

    @Test
    public void invalidFirstInstallDoesNotLeavePartialRoot() throws Exception {
        Path temp = Files.createTempDirectory("buddy-alpine-first-install");
        try {
            File root = temp.resolve("alpine").toFile();
            File staging = temp.resolve("alpine.partial").toFile();
            write(new File(staging, "partial.txt"), "not-alpine");

            try {
                Linux.publishStagedRoot(root, staging);
                fail("invalid first-install root was published");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("failed its post-install validation"));
            }

            assertFalse(root.exists());
        } finally {
            deleteTree(temp);
        }
    }

    @Test
    public void successfulFirstInstallNeedsNoRollbackCopy() throws Exception {
        Path temp = Files.createTempDirectory("buddy-alpine-first-install-valid");
        try {
            File root = temp.resolve("alpine").toFile();
            File staging = temp.resolve("alpine.partial").toFile();
            write(new File(staging, "etc/alpine-release"), "3.24.2");

            File backup = Linux.publishStagedRoot(root, staging);

            assertNull(backup);
            assertTrue(new File(root, "etc/alpine-release").isFile());
        } finally {
            deleteTree(temp);
        }
    }

    private static void write(File file, String value) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) Files.createDirectories(parent.toPath());
        Files.write(file.toPath(), value.getBytes(StandardCharsets.UTF_8));
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try { Files.deleteIfExists(path); }
                catch (IOException error) { throw new RuntimeException(error); }
            });
        }
    }
}
