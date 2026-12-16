package app.buddy.assistant;

import org.junit.Test;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ReaRuntimeInstallerShellSyntaxTest {

    @Test public void generatedSourceCheckoutRecoveryCommandPassesPosixShellSyntaxCheck() throws Exception {
        String command = ReaRuntimeInstaller.buildSourceCheckoutRecoveryCommand();
        Process process = new ProcessBuilder("sh", "-n").start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(command.getBytes(StandardCharsets.UTF_8));
        }
        int exitCode = process.waitFor();
        assertEquals("Generated REA source recovery command must be valid POSIX shell", 0, exitCode);
        assertTrue(command.contains("REA_SOURCE_RECOVERY_FAILED stage=%s exit=%s"));
        assertTrue(command.contains("stage_name=clone"));
        assertTrue(command.contains("stage_name=verify_staged_commit"));
        assertTrue(command.contains("stage_name=fsck_staged"));
        assertTrue(command.contains("stage_name=verify_installed_checkout"));
        assertTrue(command.contains("stage_name=restore_backup"));
        assertTrue(!command.contains(".buddy-rea-source-stage-failure."));
    }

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
    }

    @Test public void probeInstallerRejectsMalformedExpectedDigest() {
        try {
            ReaRuntimeInstaller.buildProbeInstallCommand("not-a-sha256");
            fail("Malformed SHA-256 was accepted");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("SHA-256"));
        }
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
