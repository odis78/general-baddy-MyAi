package app.buddy.assistant;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class RuntimeLauncherDiagnosticsTest {
    @Test public void launcherLogTailIsBoundedToRequestedBytes() throws Exception {
        File directory = Files.createTempDirectory("buddy-launcher-log").toFile();
        try {
            Files.write(new File(directory, "launcher.log").toPath(),
                    "0123456789".getBytes(StandardCharsets.UTF_8));
            assertEquals("56789", RuntimeProcessLauncher.readLauncherLogTail(directory, 5));
        } finally {
            File log = new File(directory, "launcher.log");
            if (log.exists()) assertTrue(log.delete());
            assertTrue(directory.delete());
        }
    }

    @Test public void launcherLogTailRedactsBearerCredentials() throws Exception {
        File directory = Files.createTempDirectory("buddy-launcher-secret").toFile();
        try {
            Files.write(new File(directory, "launcher.log").toPath(),
                    "Authorization: Bearer sensitive-value\\n".getBytes(StandardCharsets.UTF_8));
            String tail = RuntimeProcessLauncher.readLauncherLogTail(directory, 8192);
            assertTrue(tail.contains("[REDACTED]"));
            org.junit.Assert.assertFalse(tail.contains("sensitive-value"));
        } finally {
            File log = new File(directory, "launcher.log");
            if (log.exists()) assertTrue(log.delete());
            assertTrue(directory.delete());
        }
    }

    @Test public void missingLauncherLogProducesNoDiagnosticNoise() throws Exception {
        File directory = Files.createTempDirectory("buddy-launcher-empty").toFile();
        try {
            assertEquals("", RuntimeProcessLauncher.readLauncherLogTail(directory, 8192));
        } finally {
            assertTrue(directory.delete());
        }
    }
}
