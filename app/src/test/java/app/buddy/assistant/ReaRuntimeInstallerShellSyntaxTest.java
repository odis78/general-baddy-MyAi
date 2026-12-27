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

    @Test public void generatedBundledSkillInstallerPassesPosixShellSyntaxCheck() throws Exception {
        String command = ReaRuntimeInstaller.buildBundledSkillInstallCommand();
        Process process = new ProcessBuilder("sh", "-n").start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(command.getBytes(StandardCharsets.UTF_8));
        }
        int exitCode = process.waitFor();
        assertEquals("Generated REA skill installer must be valid POSIX shell", 0, exitCode);
        assertTrue(command.contains("backup=${backup:-}"));
    }

    @Test public void generatedReaInstallCommandPassesPosixShellSyntaxCheck() throws Exception {
        String command = ReaRuntimeInstaller.buildInstallCommand();
        Process process = new ProcessBuilder("sh", "-n").start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(command.getBytes(StandardCharsets.UTF_8));
        }
        int exitCode = process.waitFor();
        assertEquals("Generated REA installer must be valid POSIX shell", 0, exitCode);
        assertTrue(command.contains("REA_RUNTIME_INSTALL_COMMITTED=1"));
        assertTrue(command.contains("stage_name=$stage_name"));
        assertTrue(command.contains("stage_name=mcp_doctor"));
        assertTrue(command.contains("stage_name=npm_ci"));
        assertTrue(command.contains("buddy-rea-mcp-doctor-failure.json"));
        assertTrue(command.contains("buddy-rea-tools-probe-failure.json"));
    }

    @Test public void sourceCheckoutRecoveryUsesVerifiedGitObjectTransferAndRetriesTransientCloneFailures() throws Exception {
        String command = ReaRuntimeInstaller.buildSourceCheckoutRecoveryCommand();
        Process process = new ProcessBuilder("sh", "-n").start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(command.getBytes(StandardCharsets.UTF_8));
        }
        assertEquals("Generated REA source recovery must be valid POSIX shell", 0, process.waitFor());
        assertTrue(command.contains("while [ \"$attempt\" -le 3 ]"));
        assertTrue(command.contains("git clone --no-hardlinks --no-local"));
        assertTrue(command.contains("git -C \"$stage/rea-source\" fsck --full"));
        assertTrue(command.contains("git -C \"$normalized\" fsck --full"));
        assertTrue(command.contains("remote set-url origin https://github.com/morluto/rea.git"));
        assertTrue(!command.contains("cp -RL"));
    }

    @Test public void freshlyInstalledRuntimeMayProbeBeforePublishingItsMarker() throws Exception {
        String expected = ReaRuntimeInstaller.markerValueForProbe(null, true);
        assertTrue(expected.startsWith("6.5.0\nv26.13.1\n"));
    }

    @Test public void missingRuntimeMarkerIsRejectedOutsideFreshInstallPath() {
        try {
            ReaRuntimeInstaller.markerValueForProbe(null, false);
            fail("Missing REA runtime marker was accepted outside the fresh-install path");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("marker"));
        }
    }

    @Test public void probeInstallerRejectsMalformedExpectedDigest() {
        try {
            ReaRuntimeInstaller.buildProbeInstallCommand("not-a-sha256");
            fail("Malformed SHA-256 was accepted");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("SHA-256"));
        }
    }
    @Test public void probeFailureDiagnosticsAreBoundedAndRedactBearerTokens() {
        StringBuilder output = new StringBuilder();
        for (int i = 0; i < 800; i++) output.append('x');
        output.append(" Authorization: Bearer super-secret-value token=private-token\n");
        String detail = ReaRuntimeInstaller.diagnosticTail(output.toString());
        assertTrue(detail.length() <= 600);
        assertTrue(detail.contains("<redacted>"));
        assertTrue(!detail.contains("super-secret-value"));
        assertTrue(!detail.contains("private-token"));
        assertTrue(!detail.contains("\n"));
    }

    @Test public void generatedApkBootstrapCommandPassesPosixShellSyntaxCheck() throws Exception {
        String command = ReaRuntimeInstaller.buildApkBootstrapCommand();
        Process process = new ProcessBuilder("sh", "-n").start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(command.getBytes(StandardCharsets.UTF_8));
        }
        int exitCode = process.waitFor();
        assertEquals("Generated Alpine bootstrap must be valid POSIX shell", 0, exitCode);
    }

    @Test public void apkBootstrapUsesBoundedRetriesAndStrictCachedIndexFallback() {
        String command = ReaRuntimeInstaller.buildApkBootstrapCommand();
        assertTrue(command.contains("while [ \"$attempt\" -le 3 ]"));
        assertTrue(command.contains("apk search -x"));
        assertTrue(command.contains("nodejs-current=26.13.1-r0"));
        assertTrue(command.contains("nodejs-current-26.13.1-r0"));
        assertTrue(command.contains("actual_node"));
        assertTrue(command.contains("if [ \"$actual_node\" != \"v26.13.1\" ]"));
    }

}
