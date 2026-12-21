package app.buddy.assistant;

import org.junit.Test;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ReaRuntimeInstallerShellSyntaxTest {
    @Test public void generatedProbeInstallCommandPassesPosixShellSyntaxCheck() throws Exception {
        String command = ReaRuntimeInstaller.buildProbeInstallCommand(
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        Process process = new ProcessBuilder("sh", "-n").start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(command.getBytes(StandardCharsets.UTF_8));
        }
        int exitCode = process.waitFor();
        assertEquals("Generated REA probe installer must be valid POSIX shell", 0, exitCode);
        assertTrue(command.contains("REA_PROBE_READY=1"));
    }

    @Test public void probeInstallerRejectsMalformedExpectedDigest() {
        try {
            ReaRuntimeInstaller.buildProbeInstallCommand("not-a-sha256");
            fail("Malformed SHA-256 was accepted");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("SHA-256"));
        }
    }
}
