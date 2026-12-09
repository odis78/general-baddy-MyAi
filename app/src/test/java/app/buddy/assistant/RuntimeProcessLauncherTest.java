package app.buddy.assistant;

import org.junit.Test;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class RuntimeProcessLauncherTest {
    private static final String TEST_TUNNEL_ID = "tunnel_11111111111111111111111111111111";
    @Test public void credentialsStayOutOfArgvEnvironmentAndProfile() throws Exception {
        File dir = Files.createTempDirectory("buddy-launch-test").toFile();
        File binary = new File(dir, "libtunnel-client.so");
        File config = new File(dir, "buddy-myai.yaml");
        String apiKey = "test-control-plane-secret";
        String buddyToken = "test-buddy-token";
        try {
            Files.write(binary.toPath(), new byte[]{1});
            Files.write(new File(dir, RuntimeProcessLauncher.API_KEY_FILE).toPath(),
                    apiKey.getBytes(StandardCharsets.UTF_8));
            Files.write(new File(dir, RuntimeProcessLauncher.AUTH_HEADER_FILE).toPath(),
                    ("Bearer " + buddyToken).getBytes(StandardCharsets.UTF_8));
            Files.write(new File(dir, RuntimeProcessLauncher.DISCOVERY_AUTH_HEADER_FILE).toPath(),
                    ("Bearer " + buddyToken).getBytes(StandardCharsets.UTF_8));
            RuntimeProfileWriter.writeBuddyProfile(config,
                    TEST_TUNNEL_ID, dir);
            ProcessBuilder builder = RuntimeProcessLauncher.createProcessBuilder(binary, config, dir);
            assertEquals("/system/bin/sh", builder.command().get(0));
            assertTrue(builder.command().contains(binary.getAbsolutePath()));
            assertTrue(builder.command().contains(new File(dir, "buddy-supervisor.pid").getAbsolutePath()));
            assertTrue(builder.command().get(2).contains("exec"));
            assertFalse(builder.command().toString().contains(apiKey));
            assertFalse(builder.command().toString().contains(buddyToken));
            assertFalse(builder.environment().containsKey("CONTROL_PLANE_API_KEY"));
            assertFalse(builder.environment().containsKey("BUDDY_AUTH_HEADER"));
            String yaml = new String(Files.readAllBytes(config.toPath()), StandardCharsets.UTF_8);
            assertFalse(yaml.contains(apiKey));
            assertFalse(yaml.contains(buddyToken));
            assertTrue(yaml.contains("file:" + new File(dir, RuntimeProcessLauncher.API_KEY_FILE).getAbsolutePath()));
            assertTrue(yaml.contains("file:" + new File(dir, RuntimeProcessLauncher.AUTH_HEADER_FILE).getAbsolutePath()));
            assertTrue(yaml.contains("file:" + new File(dir, RuntimeProcessLauncher.DISCOVERY_AUTH_HEADER_FILE).getAbsolutePath()));
            assertFalse(yaml.contains("cloudflared:"));
            assertEquals("/system/etc/security/cacerts", builder.environment().get("SSL_CERT_DIR"));
            assertEquals(new File(dir, "libproot-loader.so").getAbsolutePath(), builder.environment().get("PROOT_LOADER"));
            assertEquals(new File(dir, "proot-tmp").getAbsolutePath(), builder.environment().get("PROOT_TMP_DIR"));
            assertEquals(dir.getAbsolutePath(), builder.environment().get("LD_LIBRARY_PATH"));
            assertEquals("exit", builder.environment().get("MCP_STDIO_FAILURE_POLICY"));
            RuntimeProcessLauncher.cleanupSecretFiles(dir);
            assertFalse(new File(dir, RuntimeProcessLauncher.API_KEY_FILE).exists());
            assertFalse(new File(dir, RuntimeProcessLauncher.AUTH_HEADER_FILE).exists());
            assertFalse(new File(dir, RuntimeProcessLauncher.DISCOVERY_AUTH_HEADER_FILE).exists());
        } finally {
            config.delete();
            new File(dir, "launcher.log").delete();
            dir.delete();
        }
    }

    @Test public void readsOnlyAValidOwnedSupervisorPid() throws Exception {
        File dir = Files.createTempDirectory("buddy-pid-test").toFile();
        File pid = new File(dir, "buddy-supervisor.pid");
        try {
            assertEquals(-1L, RuntimeProcessLauncher.readSupervisorPid(dir));
            Files.write(pid.toPath(), "12345\n".getBytes(StandardCharsets.UTF_8));
            assertEquals(12345L, RuntimeProcessLauncher.readSupervisorPid(dir));
            Files.write(pid.toPath(), "not-a-pid\n".getBytes(StandardCharsets.UTF_8));
            assertEquals(-1L, RuntimeProcessLauncher.readSupervisorPid(dir));
        } finally {
            pid.delete();
            dir.delete();
        }
    }

    @Test public void refusesToLaunchWhenExactSupervisorAlreadyOwnsProfile() throws Exception {
        File dir = Files.createTempDirectory("buddy-existing-pid").toFile();
        File proc = new File(dir, "proc");
        File binary = new File(dir, "libtunnel-client.so");
        File config = new File(dir, "buddy-myai.yaml");
        File pid = new File(dir, "buddy-supervisor.pid");
        File process = new File(proc, "12345");
        try {
            assertTrue(process.mkdirs());
            Files.write(pid.toPath(), "12345\n".getBytes(StandardCharsets.UTF_8));
            String argv = binary.getAbsolutePath() + "\0run\0--config\0"
                    + config.getAbsolutePath() + "\0";
            Files.write(new File(process, "cmdline").toPath(), argv.getBytes(StandardCharsets.UTF_8));
            try {
                RuntimeProcessLauncher.preserveOrRejectExistingSupervisor(pid, binary, config, proc);
                fail("duplicate supervisor launch was accepted");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("already running"));
            }
            assertTrue("live owner's PID marker must remain intact", pid.isFile());
        } finally {
            RuntimeProcessLauncher.cleanupSecretFiles(dir);
            new File(process, "cmdline").delete();
            process.delete();
            proc.delete();
            pid.delete();
            dir.delete();
        }
    }

    @Test public void preservesUnrelatedOrStalePidMarkerInsteadOfDeletingIt() throws Exception {
        File dir = Files.createTempDirectory("buddy-stale-pid").toFile();
        File proc = new File(dir, "proc");
        File binary = new File(dir, "libtunnel-client.so");
        File config = new File(dir, "buddy-myai.yaml");
        File pid = new File(dir, "buddy-supervisor.pid");
        File process = new File(proc, "12345");
        try {
            assertTrue(process.mkdirs());
            Files.write(pid.toPath(), "12345\n".getBytes(StandardCharsets.UTF_8));
            Files.write(new File(process, "cmdline").toPath(),
                    "/system/bin/other\0".getBytes(StandardCharsets.UTF_8));
            RuntimeProcessLauncher.preserveOrRejectExistingSupervisor(pid, binary, config, proc);
            assertFalse("original PID marker should be renamed, not deleted", pid.exists());
            File[] stale = dir.listFiles((d, name) -> name.startsWith("buddy-supervisor.pid.stale."));
            assertNotNull(stale);
            assertEquals(1, stale.length);
            assertEquals("12345", new String(Files.readAllBytes(stale[0].toPath()), StandardCharsets.UTF_8).trim());
        } finally {
            new File(process, "cmdline").delete();
            process.delete();
            proc.delete();
            File[] leftovers = dir.listFiles();
            if (leftovers != null) for (File file : leftovers) file.delete();
            dir.delete();
        }
    }

    @Test public void preservesExistingHelperTunnelIdentities() {
        assertEquals("tunnel_6ae28b8f01788191b42901f090964502", RuntimeProcessLauncher.BRIDGE_TUNNEL_ID);
        assertEquals("tunnel_6af1637e86788191aa429d5518d41938", RuntimeProcessLauncher.DROIDMCP_TUNNEL_ID);
        assertEquals("tunnel_6b02e7e420948191a1829df4a5373d20", RuntimeProcessLauncher.DEFAULT_TUNNEL_ID);
    }

    @Test public void rejectsIncompleteLaunchInputs() throws Exception {
        File dir = Files.createTempDirectory("buddy-launch-test").toFile();
        try {
            try {
                RuntimeProcessLauncher.createProcessBuilder(null, new File(dir, "config"), dir);
                fail("missing binary accepted");
            } catch (IllegalArgumentException expected) { }
        } finally {
            dir.delete();
        }
    }

    @Test public void reaUsesBuddyProfileInsteadOfFourthTunnel() throws Exception {
        File dir = Files.createTempDirectory("buddy-rea-channel").toFile();
        File binary = new File(dir, "libtunnel-client.so");
        File config = new File(dir, "buddy-myai.yaml");
        try {
            Files.write(binary.toPath(), new byte[]{1});
            app.buddy.assistant.gt.GTProfileSpec profile =
                    app.buddy.assistant.gt.GTProfileSpec.get("profile-buddy");
            assertEquals(3, app.buddy.assistant.gt.GTProfileSpec.all().size());
            assertNull(app.buddy.assistant.gt.GTProfileSpec.get("profile-rea"));
            assertEquals("tunnel_6b0070cbe1508191b1b1463fa6ffeaa2",
                    app.buddy.assistant.gt.GTProfileSpec.LEGACY_REA_TUNNEL_ID);
            ProcessBuilder builder = RuntimeProcessLauncher.createProcessBuilder(binary, config, dir, profile);
            assertTrue(builder.command().contains("--config"));
            assertTrue(builder.command().contains(config.getAbsolutePath()));
            assertTrue(builder.command().contains(new File(dir, profile.launcherPidFile).getAbsolutePath()));
            assertFalse(builder.command().contains("--profile-file"));
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File file : files) file.delete();
            dir.delete();
        }
    }

    @Test public void bridgeProfileUsesItsCanonicalConfigFlagAndPidFile() throws Exception {
        File dir = Files.createTempDirectory("buddy-bridge-profile").toFile();
        File binary = new File(dir, "libtunnel-client.so");
        File config = new File(dir, "stdio-mcp.yaml");
        try {
            Files.write(binary.toPath(), new byte[]{1});
            app.buddy.assistant.gt.GTProfileSpec profile =
                    app.buddy.assistant.gt.GTProfileSpec.get("profile-bridge");
            ProcessBuilder builder = RuntimeProcessLauncher.createProcessBuilder(binary, config, dir, profile);
            assertTrue(builder.command().contains("--config"));
            assertTrue(builder.command().contains(config.getAbsolutePath()));
            assertTrue(builder.command().contains(new File(dir, profile.launcherPidFile).getAbsolutePath()));
            assertFalse(builder.command().contains("--profile-file"));
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File file : files) file.delete();
            dir.delete();
        }
    }
}
