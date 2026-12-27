package app.buddy.assistant;

import app.jiti.controlcenter.core.ProcessIdentity;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.stream.Stream;

import static org.junit.Assert.*;

public final class RuntimeProcessLauncherProcIdentityTest {
    @Test
    public void verifiesPinnedProcessWithoutDereferencingProcExe() throws Exception {
        Path root = Files.createTempDirectory("buddy-proc-identity");
        try {
            File binary = root.resolve("libtunnel-client.so").toFile();
            File config = root.resolve("stdio-mcp.yaml").toFile();
            Files.write(binary.toPath(), new byte[]{1, 2, 3});
            Files.write(config.toPath(), new byte[]{4, 5, 6});

            File process = root.resolve("proc/4242").toFile();
            assertTrue(process.mkdirs());
            String commandLine = binary.getAbsolutePath() + "\0run\0--config\0"
                    + config.getAbsolutePath() + "\0";
            Files.write(new File(process, "cmdline").toPath(),
                    commandLine.getBytes(StandardCharsets.UTF_8));
            Files.write(new File(process, "status").toPath(),
                    "Name:\ttunnel-client\nUid:\t10042\t10042\t10042\t10042\n"
                            .getBytes(StandardCharsets.UTF_8));

            String[] statFields = new String[20];
            Arrays.fill(statFields, "0");
            statFields[0] = "S";
            statFields[19] = "987654";
            Files.write(new File(process, "stat").toPath(),
                    ("4242 (tunnel-client) " + String.join(" ", statFields))
                            .getBytes(StandardCharsets.US_ASCII));

            // Deliberately omit proc/4242/exe. PR_SET_DUMPABLE=0 makes that
            // procfs symlink inaccessible to the same-UID Android parent.
            ProcessIdentity identity = RuntimeProcessLauncher.readProcessIdentity(
                    process, binary, config, 10042);

            assertNotNull(identity);
            assertEquals(4242, identity.pid);
            assertEquals("987654", identity.startTime);
            assertEquals(binary.getCanonicalPath(), identity.executable);
            assertTrue(identity.matchesStable(4242, "987654", binary.getCanonicalPath(),
                    config.getAbsolutePath()));
        } finally {
            try (Stream<Path> paths = Files.walk(root)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); }
                    catch (Exception error) { throw new RuntimeException(error); }
                });
            }
        }
    }

    @Test
    public void liveSupervisorPidOrIdentityMarkerPreventsRootReplacement() throws Exception {
        Path root = Files.createTempDirectory("buddy-live-supervisor-marker");
        try {
            File runtimeDir = root.resolve("runtime/bridge-tunnel").toFile();
            File procRoot = root.resolve("proc").toFile();
            assertTrue(runtimeDir.mkdirs());
            assertTrue(procRoot.mkdirs());

            Files.write(new File(runtimeDir, "buddy-supervisor.pid").toPath(),
                    "4244\n".getBytes(StandardCharsets.UTF_8));
            assertTrue(new File(procRoot, "4244").mkdirs());
            assertTrue(RuntimeProcessLauncher.hasLiveSupervisorMarker(runtimeDir, procRoot));

            Files.delete(new File(runtimeDir, "buddy-supervisor.pid").toPath());
            Files.write(new File(runtimeDir, "buddy-supervisor.identity").toPath(),
                    "4245\n987656\n/pinned/tunnel-client\n/profile.yaml\n"
                            .getBytes(StandardCharsets.UTF_8));
            assertTrue(new File(procRoot, "4245").mkdirs());
            assertTrue(RuntimeProcessLauncher.hasLiveSupervisorMarker(runtimeDir, procRoot));

            new File(procRoot, "4244").delete();
            new File(procRoot, "4245").delete();
            assertFalse(RuntimeProcessLauncher.hasLiveSupervisorMarker(runtimeDir, procRoot));
        } finally {
            try (Stream<Path> paths = Files.walk(root)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); }
                    catch (Exception error) { throw new RuntimeException(error); }
                });
            }
        }
    }

    @Test
    public void unreadableSupervisorIdentityFailsClosedForRootReplacement() throws Exception {
        Path root = Files.createTempDirectory("buddy-unreadable-supervisor-marker");
        try {
            File runtimeDir = root.resolve("runtime/droidmcp-tunnel").toFile();
            File procRoot = root.resolve("proc").toFile();
            assertTrue(runtimeDir.mkdirs());
            assertTrue(procRoot.mkdirs());
            Files.write(new File(runtimeDir, "buddy-supervisor.identity").toPath(),
                    "not-a-pid\n".getBytes(StandardCharsets.UTF_8));
            assertTrue(RuntimeProcessLauncher.hasLiveSupervisorMarker(runtimeDir, procRoot));
        } finally {
            try (Stream<Path> paths = Files.walk(root)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); }
                    catch (Exception error) { throw new RuntimeException(error); }
                });
            }
        }
    }

    @Test
    public void rejectsWrongUidAndWrongConfigEvenWhenProcExeIsUnavailable() throws Exception {
        Path root = Files.createTempDirectory("buddy-proc-identity-reject");
        try {
            File binary = root.resolve("libtunnel-client.so").toFile();
            File config = root.resolve("stdio-mcp.yaml").toFile();
            File process = root.resolve("proc/4243").toFile();
            assertTrue(process.mkdirs());
            Files.write(binary.toPath(), new byte[]{1});
            Files.write(config.toPath(), new byte[]{2});
            String commandLine = binary.getAbsolutePath() + "\0run\0--config\0"
                    + config.getAbsolutePath() + "\0";
            Files.write(new File(process, "cmdline").toPath(), commandLine.getBytes(StandardCharsets.UTF_8));
            Files.write(new File(process, "status").toPath(),
                    "Uid:\t10043\t10043\t10043\t10043\n".getBytes(StandardCharsets.UTF_8));
            String[] statFields = new String[20];
            Arrays.fill(statFields, "0");
            statFields[0] = "S";
            statFields[19] = "987655";
            Files.write(new File(process, "stat").toPath(),
                    ("4243 (tunnel-client) " + String.join(" ", statFields))
                            .getBytes(StandardCharsets.US_ASCII));

            assertNull(RuntimeProcessLauncher.readProcessIdentity(process, binary, config, 10042));
            assertNull(RuntimeProcessLauncher.readProcessIdentity(process, binary,
                    root.resolve("other.yaml").toFile(), 10043));
        } finally {
            try (Stream<Path> paths = Files.walk(root)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); }
                    catch (Exception error) { throw new RuntimeException(error); }
                });
            }
        }
    }
}
