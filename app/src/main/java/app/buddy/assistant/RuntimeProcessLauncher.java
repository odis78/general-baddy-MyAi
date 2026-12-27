package app.buddy.assistant;

import android.content.Context;
import android.system.Os;
import android.system.OsConstants;
import android.os.Build;
import android.os.Environment;

import app.jiti.controlcenter.core.ProcessIdentity;
import app.jiti.controlcenter.core.SecretRedactor;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** Starts the hardened Tunnel Client as a native Android child process, outside the agent PRoot. */
final class RuntimeProcessLauncher {
    static final String API_KEY_SECRET = "tunnel_control_plane_api_key";
    // Preserve the existing main tunnel identity. Test225 takes it over only after legacy health port 39073 is free.
    static final String DEFAULT_TUNNEL_ID = "tunnel_6b02e7e420948191a1829df4a5373d20";
    static final String BRIDGE_TUNNEL_ID = "tunnel_6ae28b8f01788191b42901f090964502";
    static final String DROIDMCP_TUNNEL_ID = "tunnel_6af1637e86788191aa429d5518d41938";
    static final String API_KEY_FILE = "control-plane-api-key";
    static final String AUTH_HEADER_FILE = "buddy-auth-header";
    static final String DISCOVERY_AUTH_HEADER_FILE = "buddy-discovery-auth-header";

    private RuntimeProcessLauncher() { }

    static Process startConfigured(Context context) throws Exception {
        Context app = context.getApplicationContext();
        boolean includeReaChannel = app.getSharedPreferences("runtime", Context.MODE_PRIVATE)
                .getBoolean("rea_enabled", true)
                && !LegacyRuntimeConflictDetector.hasLegacyReaConflict()
                && ReaRuntimeInstaller.isReady(app);
        return startConfigured(app, includeReaChannel);
    }

    static Process startConfigured(Context context, boolean includeReaChannel) throws Exception {
        Context app = context.getApplicationContext();
        String apiKey = Secrets.get(app, API_KEY_SECRET);
        String buddyToken = Prefs.token(app);
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new IllegalStateException("Buddy Tunnel Client API key is not configured");
        }
        if (buddyToken == null || buddyToken.trim().isEmpty()) {
            throw new IllegalStateException("Buddy MCP authentication token is unavailable");
        }
        String tunnelId = app.getSharedPreferences("runtime", Context.MODE_PRIVATE)
                .getString("tunnel_id", DEFAULT_TUNNEL_ID);
        File runtimeDir = new File(app.getFilesDir(), "runtime/tunnel-client");
        if (!runtimeDir.isDirectory() && !runtimeDir.mkdirs()) {
            throw new IOException("Buddy runtime directory could not be created");
        }
        chmod(runtimeDir, 0700, "Buddy runtime directory permissions could not be secured");
        File apiKeyFifo = new File(runtimeDir, API_KEY_FILE);
        File authHeaderFifo = new File(runtimeDir, AUTH_HEADER_FILE);
        File discoveryHeaderFifo = new File(runtimeDir, DISCOVERY_AUTH_HEADER_FILE);
        File binary = RuntimeBinaryLocator.locate(app);
        File config = new File(runtimeDir, "buddy-myai.yaml");
        preserveOrRejectExistingSupervisor(new File(runtimeDir, "buddy-supervisor.pid"),
                binary, config, new File("/proc"));
        Process process = null;
        try {
            createSecretFifo(apiKeyFifo);
            createSecretFifo(authHeaderFifo);
            createSecretFifo(discoveryHeaderFifo);
            java.util.List<String> reaCommand = null;
            if (includeReaChannel
                    && app.getSharedPreferences("runtime", Context.MODE_PRIVATE).getBoolean("rea_enabled", true)
                    && !LegacyRuntimeConflictDetector.hasLegacyReaConflict()) {
                Map<String, String> guestEnvironment = new java.util.LinkedHashMap<>();
                guestEnvironment.put("REA_ROOT", "/root/rea");
                guestEnvironment.put("REA_MCP_INPUT_SCHEMA_PROFILE", "compact");
                guestEnvironment.put("REA_MCP_OUTPUT_SCHEMA_PROFILE", "off");
                guestEnvironment.put("REA_MCP_MAX_RESPONSE_BYTES", "10485760");
                reaCommand = Linux.commandAt(app, "/root/rea", guestEnvironment,
                        "/usr/bin/node", "/root/rea/scripts/rea.mjs", "mcp");
            }
            RuntimeProfileWriter.writeBuddyProfile(config, tunnelId, runtimeDir, reaCommand);
            chmod(config, 0600, "Buddy runtime profile permissions could not be secured");
            ensureSecureFile(new File(runtimeDir, "launcher.log"));
            ensureSecureFile(new File(runtimeDir, "tunnel-client.log"));
            process = createProcessBuilder(binary, config, runtimeDir).start();
            writeSupervisorPid(process, binary, config, runtimeDir);
            handoffSecrets(process, apiKeyFifo, apiKey, authHeaderFifo,
                    "Bearer " + buddyToken, discoveryHeaderFifo, "Bearer " + buddyToken);
            cleanupSecretFiles(runtimeDir);
            return process;
        } catch (Exception e) {
            cleanupFailedLaunch(process, runtimeDir);
            cleanupSecretFiles(runtimeDir);
            throw e;
        }
    }

    static Process startBridgeConfigured(Context context) throws Exception {
        Context app = context.getApplicationContext();
        // Bridge imports the pinned REA source tree; verify/repair that checkout before using /root/rea-source.
        ReaRuntimeInstaller.ensureSourceCheckout(app);
        Map<String, String> guestEnvironment = new java.util.LinkedHashMap<>();
        guestEnvironment.put("BUDDY_BRIDGE_REA_ROOT", "/root/rea-source");
        guestEnvironment.put("BUDDY_ANDROID_PACKAGE", app.getPackageName());
        java.util.List<String> command = Linux.commandAtWithSystem(app, "/root/rea-source", guestEnvironment,
                "/usr/bin/node", "/root/bridge/server/index.mjs");
        return startStdioConfigured(app, "bridge-tunnel", BRIDGE_TUNNEL_ID, command);
    }

    static Process startDroidMcpConfigured(Context context) throws Exception {
        Context app = context.getApplicationContext();
        Map<String, String> guestEnvironment = new java.util.LinkedHashMap<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            throw new IllegalStateException("Grant all-files access to enable the read-only DroidMCP filesystem tunnel");
        }
        File buddyShare = new File(app.getFilesDir(), "droidmcp-share");
        if (!buddyShare.isDirectory() && !buddyShare.mkdirs()) {
            throw new IOException("Dedicated Buddy DroidMCP share directory could not be created");
        }
        chmod(buddyShare, 0700, "Dedicated Buddy DroidMCP share permissions could not be secured");
        File sharedStorage = new File("/storage/emulated/0");
        if (!sharedStorage.isDirectory()) {
            throw new IOException("Android shared storage is unavailable for read-only DroidMCP");
        }
        guestEnvironment.put("DROIDMCP_ROOT", "/root/droidmcp-root/shared");
        guestEnvironment.put("DROIDMCP_BUDDY_WORK_ROOT", "/root/droidmcp-root/buddy");
        java.util.List<String> command = Linux.commandAtWithDroidMcpRoots(app, "/root/droidmcp-root", guestEnvironment,
                buddyShare, sharedStorage, "/usr/bin/node", "/root/droidmcp/server/index.mjs");
        return startStdioConfigured(app, "droidmcp-tunnel", DROIDMCP_TUNNEL_ID, command);
    }

    private static Process startStdioConfigured(Context app, String runtimeName, String tunnelId,
                                                java.util.List<String> command) throws Exception {
        String apiKey = Secrets.get(app, API_KEY_SECRET);
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new IllegalStateException("Buddy Tunnel Client API key is not configured");
        }
        File runtimeDir = new File(app.getFilesDir(), "runtime/" + runtimeName);
        if (!runtimeDir.isDirectory() && !runtimeDir.mkdirs()) {
            throw new IOException("stdio MCP runtime directory could not be created");
        }
        chmod(runtimeDir, 0700, "stdio MCP runtime directory permissions could not be secured");
        File apiKeyFifo = new File(runtimeDir, API_KEY_FILE);
        File binary = RuntimeBinaryLocator.locate(app);
        RuntimeBinaryLocator.locateProot(app);
        File config = new File(runtimeDir, "stdio-mcp.yaml");
        preserveOrRejectExistingSupervisor(new File(runtimeDir, "buddy-supervisor.pid"),
                binary, config, new File("/proc"));
        Process process = null;
        try {
            createSecretFifo(apiKeyFifo);
            // Each helper is a separate Tunnel Client profile and must bind its required main channel.
            RuntimeProfileWriter.writeStdioProfile(config, tunnelId, runtimeDir, command);
            chmod(config, 0600, "stdio MCP runtime profile permissions could not be secured");
            ensureSecureFile(new File(runtimeDir, "launcher.log"));
            ensureSecureFile(new File(runtimeDir, "tunnel-client.log"));
            process = createProcessBuilder(binary, config, runtimeDir).start();
            writeSupervisorPid(process, binary, config, runtimeDir);
            // Stdio MCP children have no HTTP Authorization header; only the control-plane key is handed off.
            handoffSecrets(process, apiKeyFifo, apiKey, null, null, null, null);
            cleanupSecretFiles(runtimeDir);
            return process;
        } catch (Exception e) {
            cleanupFailedLaunch(process, runtimeDir);
            cleanupSecretFiles(runtimeDir);
            throw e;
        }
    }

    static ProcessBuilder createProcessBuilder(File binary, File config, File runtimeDir) {
        return createProcessBuilder(binary, config, runtimeDir, new File("/proc"),
                android.os.Process.myUid());
    }

    // Explicit proc-root/UID seam keeps process ownership checks deterministic in local JVM tests.
    static ProcessBuilder createProcessBuilder(File binary, File config, File runtimeDir,
                                               File procRoot, int expectedUid) {
        if (binary == null || config == null || runtimeDir == null || procRoot == null) {
            throw new IllegalArgumentException("Runtime launch inputs are incomplete");
        }
        File supervisorPid = new File(runtimeDir, "buddy-supervisor.pid");
        preserveOrRejectExistingSupervisor(supervisorPid, binary, config, procRoot, expectedUid);
        ProcessBuilder builder = new ProcessBuilder(Arrays.asList(
                binary.getAbsolutePath(), "run", "--config", config.getAbsolutePath()));
        builder.directory(runtimeDir);
        Map<String, String> env = builder.environment();
        env.clear();
        env.put("HOME", runtimeDir.getAbsolutePath());
        env.put("TMPDIR", runtimeDir.getAbsolutePath());
        env.put("LANG", "C.UTF-8");
        env.put("PATH", binary.getParentFile().getAbsolutePath());
        // Go's Linux cert pool reads Android's system trust directory through this explicit override.
        env.put("SSL_CERT_DIR", "/system/etc/security/cacerts");
        File prootTmp = new File(runtimeDir, "proot-tmp");
        if (!prootTmp.isDirectory() && !prootTmp.mkdirs()) {
            throw new IllegalStateException("Buddy PRoot temporary directory could not be created");
        }
        env.put("PROOT_LOADER", new File(binary.getParentFile(), "libproot-loader.so").getAbsolutePath());
        env.put("PROOT_TMP_DIR", prootTmp.getAbsolutePath());
        env.put("LD_LIBRARY_PATH", binary.getParentFile().getAbsolutePath());
        env.put("MCP_STDIO_FAILURE_POLICY", "exit");
        // Credential values are handed over through one-shot FIFOs, never argv or environment.
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(new File(runtimeDir, "launcher.log")));
        return builder;
    }

    /** Bounded, secret-redacted tail of the combined stdout/stderr log for post-exit diagnosis. */
    static String readLauncherLogTail(File runtimeDir, int maxBytes) {
        if (runtimeDir == null || maxBytes < 1) return "";
        File log = new File(runtimeDir, "launcher.log");
        if (!log.isFile()) return "";
        int limit = Math.min(maxBytes, 8192);
        try (RandomAccessFile file = new RandomAccessFile(log, "r")) {
            long length = file.length();
            long start = Math.max(0L, length - limit);
            byte[] bytes = new byte[(int) (length - start)];
            file.seek(start);
            file.readFully(bytes);
            String value = new String(bytes, StandardCharsets.UTF_8);
            value = value.replaceAll("[\\p{Cntrl}&&[^\\r\\n\\t]]", "");
            return SecretRedactor.redact(value).trim();
        } catch (Exception ignored) {
            return "launcher.log could not be read";
        }
    }

    private static void cleanupFailedLaunch(Process process, File runtimeDir) {
        if (process != null) {
            process.destroyForcibly();
            try { process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); }
        }
        if (process == null || !process.isAlive()) {
            int pid = -1;
            File pidFile = new File(runtimeDir, "buddy-supervisor.pid");
            try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(pidFile))) {
                String value = reader.readLine();
                if (value != null) pid = Integer.parseInt(value.trim());
            } catch (Exception ignored) { }
            if (pid > 0 && !new File("/proc/" + pid).exists()) {
                pidFile.delete();
                new File(runtimeDir, "buddy-supervisor.identity").delete();
            }
        }
    }

    private static void writeSupervisorPid(Process process, File binary, File config,
                                            File runtimeDir) throws IOException {
        if (process == null || binary == null || config == null || runtimeDir == null || !process.isAlive()) {
            throw new IOException("Tunnel Client exited before its PID could be recorded");
        }
        app.jiti.controlcenter.core.ProcessIdentity identity =
                findStartedProcess(process, binary, config);
        if (identity == null) throw new IOException("Could not verify the newly started Tunnel Client in /proc");
        File pidTarget = new File(runtimeDir, "buddy-supervisor.pid");
        File identityTarget = new File(runtimeDir, "buddy-supervisor.identity");
        writePrivateAtomic(identityTarget, identity.pid + "\n" + identity.startTime + "\n"
                + identity.executable + "\n" + config.getAbsolutePath() + "\n");
        writePrivateAtomic(pidTarget, Long.toString(identity.pid) + "\n");
    }

    private static app.jiti.controlcenter.core.ProcessIdentity findStartedProcess(
            Process process, File binary, File config) throws IOException {
        long deadline = System.currentTimeMillis() + 4000;
        File procRoot = new File("/proc");
        while (System.currentTimeMillis() < deadline && process.isAlive()) {
            File[] entries = procRoot.listFiles();
            if (entries != null) {
                for (File entry : entries) {
                    if (!entry.isDirectory() || !entry.getName().matches("[0-9]+")) continue;
                    try {
                        ProcessIdentity identity = readProcessIdentity(
                                entry, binary, config, android.os.Process.myUid());
                        if (identity != null) return identity;
                    } catch (Exception ignored) { }
                }
            }
            try { Thread.sleep(50); }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while verifying Tunnel Client process identity", error);
            }
        }
        return null;
    }

    /**
     * Verifies the pinned Tunnel Client using its exact exec argv, UID and kernel start time.
     *
     * The 2.7.28 runtime sets PR_SET_DUMPABLE=0. On Android/Linux this intentionally makes
     * /proc/<pid>/exe inaccessible even to the same-UID parent, while cmdline/status/stat
     * remain readable. The binary path stored as executable identity is therefore the
     * canonical, checksum-verified binary passed to execve, not a dereference of /proc/exe.
     */
    static ProcessIdentity readProcessIdentity(File processDirectory, File binary,
                                                File config, int expectedUid) throws IOException {
        if (processDirectory == null || binary == null || config == null
                || !processDirectory.isDirectory()) return null;
        int pid;
        try { pid = Integer.parseInt(processDirectory.getName()); }
        catch (NumberFormatException ignored) { return null; }
        String commandLine = new String(
                Files.readAllBytes(new File(processDirectory, "cmdline").toPath()),
                StandardCharsets.UTF_8);
        String[] args = commandLine.split("\\u0000", -1);
        if (args.length < 4 || !binary.getAbsolutePath().equals(args[0])
                || !"run".equals(args[1]) || !"--config".equals(args[2])
                || !config.getAbsolutePath().equals(args[3])) return null;
        if (!processUidMatches(processDirectory, expectedUid)) return null;
        String startTime = processStartTime(processDirectory);
        String executable = binary.getCanonicalPath();
        return new ProcessIdentity(pid, startTime, executable, commandLine);
    }

    private static boolean processUidMatches(File processDirectory, int expectedUid) throws IOException {
        File status = new File(processDirectory, "status");
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(status))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("Uid:")) {
                    String[] values = line.substring(4).trim().split("\\s+");
                    return values.length > 0 && Integer.parseInt(values[0]) == expectedUid;
                }
            }
        }
        return false;
    }

    private static String processStartTime(File processDirectory) throws IOException {
        String stat = new String(java.nio.file.Files.readAllBytes(
                new File(processDirectory, "stat").toPath()), StandardCharsets.US_ASCII);
        int close = stat.lastIndexOf(')');
        if (close < 0 || close + 2 >= stat.length()) throw new IOException("Malformed /proc stat");
        String[] fields = stat.substring(close + 2).trim().split("\\s+");
        if (fields.length <= 19) throw new IOException("Missing process start time in /proc stat");
        return fields[19];
    }

    static void writePrivateAtomic(File target, String value) throws IOException {
        File staging = new File(target.getParentFile(), target.getName() + ".installing");
        try (FileOutputStream output = new FileOutputStream(staging, false)) {
            output.write(value.getBytes(StandardCharsets.UTF_8));
            output.getFD().sync();
        }
        try {
            Os.chmod(staging.getAbsolutePath(), 0600);
            if (!staging.renameTo(target)) throw new IOException("Private runtime identity file could not be published atomically");
        } catch (android.system.ErrnoException error) {
            throw new IOException("Private runtime identity file permissions could not be secured", error);
        } finally {
            if (staging.exists()) staging.delete();
        }
    }

    /**
     * Never discard a supervisor PID marker until its owner has been checked.
     * A live process with this exact executable/arguments is already the owner;
     * a dead or unrelated PID marker is retained under a stale name for audit.
     */
    static void preserveOrRejectExistingSupervisor(File pidFile, File binary, File config,
                                                    File procRoot) {
        preserveOrRejectExistingSupervisor(pidFile, binary, config, procRoot,
                android.os.Process.myUid());
    }

    // Explicit UID seam keeps /proc ownership checks deterministic in local JVM tests.
    static void preserveOrRejectExistingSupervisor(File pidFile, File binary, File config,
                                                    File procRoot, int expectedUid) {
        if (pidFile == null) return;
        File identityFile = new File(pidFile.getParentFile(), "buddy-supervisor.identity");
        long pid = -1;
        if (pidFile.isFile()) {
            try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(pidFile))) {
                String value = reader.readLine();
                if (value != null) pid = Long.parseLong(value.trim());
            } catch (Exception ignored) { }
        }

        if (pid > 0 && procRoot != null) {
            File processDirectory = new File(procRoot, Long.toString(pid));
            if (processDirectory.exists()) {
                File cmdline = new File(processDirectory, "cmdline");
                if (!cmdline.isFile() || !cmdline.canRead()) {
                    throw new IllegalStateException("Existing supervisor PID cannot be verified; refusing a duplicate runtime launch");
                }
                String raw;
                try {
                    raw = new String(Files.readAllBytes(cmdline.toPath()), StandardCharsets.UTF_8);
                } catch (IOException error) {
                    throw new IllegalStateException("Existing supervisor command line cannot be verified; refusing a duplicate runtime launch", error);
                }
                String[] args = raw.split("\\u0000", -1);
                if (args.length >= 4
                        && binary.getAbsolutePath().equals(args[0])
                        && "run".equals(args[1])
                        && "--config".equals(args[2])
                        && config.getAbsolutePath().equals(args[3])) {
                    boolean sameUid;
                    try { sameUid = processUidMatches(processDirectory, expectedUid); }
                    catch (IOException error) {
                        throw new IllegalStateException("Existing supervisor UID cannot be verified; refusing a duplicate runtime launch", error);
                    }
                    if (sameUid) {
                        throw new IllegalStateException("Buddy Tunnel Client is already running with this runtime profile (PID " + pid + ")");
                    }
                }
            }
        }

        String suffix = ".stale." + System.currentTimeMillis();
        if (pidFile.exists()) {
            File stalePid = new File(pidFile.getParentFile(), pidFile.getName() + suffix);
            if (!pidFile.renameTo(stalePid)) {
                throw new IllegalStateException("Stale Buddy supervisor PID marker could not be preserved");
            }
        }
        if (identityFile.exists()) {
            File staleIdentity = new File(identityFile.getParentFile(), identityFile.getName() + suffix);
            if (!identityFile.renameTo(staleIdentity)) {
                throw new IllegalStateException("Stale Buddy process identity marker could not be preserved");
            }
        }

        ProcessIdentity orphan = findAnyMatchingProcess(binary, config, procRoot, expectedUid);
        if (orphan != null) {
            try {
                writePrivateAtomic(identityFile, orphan.pid + "\n" + orphan.startTime + "\n"
                        + orphan.executable + "\n" + config.getAbsolutePath() + "\n");
                writePrivateAtomic(pidFile, orphan.pid + "\n");
            } catch (IOException error) {
                throw new IllegalStateException("Matching Tunnel Client process found but its identity could not be safely adopted", error);
            }
            throw new IllegalStateException("Matching Tunnel Client process found without a trusted PID marker; adopted identity and refused duplicate launch (PID " + orphan.pid + ")");
        }
    }

    static ProcessIdentity findAnyMatchingProcess(File binary, File config, File procRoot) {
        return findAnyMatchingProcess(binary, config, procRoot, android.os.Process.myUid());
    }

    static ProcessIdentity findAnyMatchingProcess(File binary, File config, File procRoot, int expectedUid) {
        if (binary == null || config == null || procRoot == null) return null;
        File[] entries = procRoot.listFiles();
        if (entries == null) return null;
        ProcessIdentity found = null;
        for (File entry : entries) {
            if (!entry.isDirectory() || !entry.getName().matches("[0-9]+")) continue;
            try {
                int pid = Integer.parseInt(entry.getName());
                ProcessIdentity identity = readProcessIdentity(entry, binary, config, expectedUid);
                if (identity == null) continue;
                if (found != null) throw new IllegalStateException("Multiple matching Tunnel Client processes found; refusing to choose an owner");
                found = identity;
            } catch (IllegalStateException error) {
                throw error;
            } catch (Exception ignored) { }
        }
        return found;
    }

    static ProcessIdentity adoptOrphanedSupervisor(File binary, File config, File runtimeDir) throws IOException {
        ProcessIdentity identity = findAnyMatchingProcess(binary, config, new File("/proc"));
        if (identity == null) return null;
        File identityFile = new File(runtimeDir, "buddy-supervisor.identity");
        File pidFile = new File(runtimeDir, "buddy-supervisor.pid");
        writePrivateAtomic(identityFile, identity.pid + "\n" + identity.startTime + "\n"
                + identity.executable + "\n" + config.getAbsolutePath() + "\n");
        writePrivateAtomic(pidFile, identity.pid + "\n");
        return identity;
    }

    /** True only when the supplied PID currently has a /proc directory. */
    static boolean processDirectoryExists(File procRoot, int pid) {
        return procRoot != null && pid > 0 && new File(procRoot, Integer.toString(pid)).isDirectory();
    }

    /**
     * Refuse to replace an Alpine root while any managed Tunnel Client may still
     * depend on it. PID markers are treated conservatively; a live PID is enough
     * to preserve the existing root, even if its identity needs later repair.
     */
    static boolean hasAnyRunningManagedProcess(Context context) {
        if (context == null
                || LegacyRuntimeConflictDetector.hasLegacyReaConflict()
                || LegacyRuntimeConflictDetector.hasLegacyBridgeConflict()
                || LegacyRuntimeConflictDetector.hasLegacyDroidMcpConflict()
                || LegacyRuntimeConflictDetector.hasLegacyBuddyConflict()) return true;
        Context app = context.getApplicationContext();
        File procRoot = new File("/proc");
        String[] runtimePaths = {
                "runtime/tunnel-client",
                "runtime/bridge-tunnel",
                "runtime/droidmcp-tunnel"
        };
        String[] configNames = {
                "buddy-myai.yaml",
                "stdio-mcp.yaml",
                "stdio-mcp.yaml"
        };
        File[] runtimeDirs = new File[runtimePaths.length];
        for (int i = 0; i < runtimePaths.length; i++) {
            runtimeDirs[i] = new File(app.getFilesDir(), runtimePaths[i]);
            if (hasLiveSupervisorMarker(runtimeDirs[i], procRoot)) return true;
        }

        final File binary;
        try {
            binary = RuntimeBinaryLocator.locate(app);
        } catch (IOException unavailable) {
            // If the pinned executable cannot be verified, do not risk replacing
            // a root that an older still-running process may be using.
            return true;
        }
        for (int i = 0; i < runtimeDirs.length; i++) {
            File config = new File(runtimeDirs[i], configNames[i]);
            try {
                if (findAnyMatchingProcess(binary, config, procRoot) != null) return true;
            } catch (RuntimeException ambiguous) {
                return true;
            }
        }
        return false;
    }

    static boolean hasLiveSupervisorMarker(File runtimeDir, File procRoot) {
        if (runtimeDir == null || procRoot == null) return false;
        long pid = readSupervisorPid(runtimeDir);
        if (pid > 0 && pid <= Integer.MAX_VALUE && processDirectoryExists(procRoot, (int) pid)) {
            return true;
        }
        File identityFile = new File(runtimeDir, "buddy-supervisor.identity");
        if (!identityFile.isFile()) return false;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(identityFile))) {
            String value = reader.readLine();
            long identityPid = value == null ? -1 : Long.parseLong(value.trim());
            return identityPid > 0 && identityPid <= Integer.MAX_VALUE
                    && processDirectoryExists(procRoot, (int) identityPid);
        } catch (Exception unreadable) {
            // An unreadable identity marker is not proof of a dead process.
            return true;
        }
    }

    static long readSupervisorPid(File runtimeDir) {
        if (runtimeDir == null) return -1;
        File pidFile = new File(runtimeDir, "buddy-supervisor.pid");
        if (!pidFile.isFile()) return -1;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(pidFile))) {
            String value = reader.readLine();
            long pid = value == null ? -1 : Long.parseLong(value.trim());
            return pid > 0 ? pid : -1;
        } catch (Exception ignored) {
            return -1;
        }
    }

    private static void createSecretFifo(File fifo) throws IOException {
        if (fifo.exists() && !fifo.delete()) throw new IOException("Could not replace stale credential FIFO");
        try {
            Os.mkfifo(fifo.getAbsolutePath(), 0600);
        } catch (android.system.ErrnoException e) {
            throw new IOException("Could not create one-shot credential FIFO", e);
        }
    }

    private static void handoffSecrets(Process process,
                                       File apiFifo, String apiKey,
                                       File authFifo, String authHeader,
                                       File discoveryFifo, String discoveryHeader) throws IOException {
        AtomicReference<IOException> failure = new AtomicReference<>();
        Thread apiWriter = writer(process, apiFifo, apiKey, failure);
        Thread authWriter = authFifo == null ? null : writer(process, authFifo, authHeader, failure);
        Thread discoveryWriter = discoveryFifo == null ? null : writer(process, discoveryFifo, discoveryHeader, failure);
        apiWriter.start();
        if (authWriter != null) authWriter.start();
        if (discoveryWriter != null) discoveryWriter.start();

        try {
            long deadline = System.currentTimeMillis() + 15000;
            while (apiWriter.isAlive()
                    || (authWriter != null && authWriter.isAlive())
                    || (discoveryWriter != null && discoveryWriter.isAlive())) {
                if (failure.get() != null) throw failure.get();
                if (!process.isAlive()) throw new IOException("Tunnel Client exited during credential handoff");
                if (System.currentTimeMillis() >= deadline) throw new IOException("Tunnel Client credential handoff timed out");
                try {
                    Thread.sleep(40);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Tunnel Client credential handoff interrupted", e);
                }
            }
            if (failure.get() != null) throw failure.get();
        } finally {
            stopWriters(apiWriter, authWriter, discoveryWriter);
        }
    }

    /**
     * Ensure credential writers do not outlive the handoff attempt. FIFO opens are
     * non-blocking and retry sleeps are interruptible, so cancellation is bounded.
     */
    private static void stopWriters(Thread... writers) {
        for (Thread writer : writers) {
            if (writer != null && writer.isAlive()) writer.interrupt();
        }
        boolean interrupted = false;
        long deadline = System.currentTimeMillis() + 1000;
        for (Thread writer : writers) {
            if (writer == null) continue;
            while (writer.isAlive()) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) break;
                try {
                    writer.join(Math.min(remaining, 100));
                } catch (InterruptedException e) {
                    interrupted = true;
                    break;
                }
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private static Thread writer(Process process, File fifo, String value,
                                 AtomicReference<IOException> failure) {
        Thread thread = new Thread(() -> {
            try {
                writeSecretFifo(fifo, value, process);
            } catch (IOException e) {
                failure.compareAndSet(null, e);
            }
        }, "buddy-runtime-secret-" + fifo.getName());
        thread.setDaemon(true);
        return thread;
    }

    private static void writeSecretFifo(File fifo, String value, Process process) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        try {
            long deadline = System.currentTimeMillis() + 12000;
            while (System.currentTimeMillis() < deadline) {
                if (!process.isAlive()) throw new IOException("Tunnel Client exited before reading credential FIFO");
                FileDescriptor fd = null;
                try {
                    fd = Os.open(fifo.getAbsolutePath(), OsConstants.O_WRONLY | OsConstants.O_NONBLOCK, 0600);
                    int offset = 0;
                    while (offset < bytes.length) {
                        if (!process.isAlive()) {
                            throw new IOException("Tunnel Client exited during credential FIFO write");
                        }
                        if (System.currentTimeMillis() >= deadline) {
                            throw new IOException("Tunnel Client credential FIFO write timed out");
                        }
                        try {
                            int written = Os.write(fd, bytes, offset, bytes.length - offset);
                            if (written <= 0) throw new IOException("Credential FIFO write made no progress");
                            offset += written;
                        } catch (android.system.ErrnoException e) {
                            if (e.errno != OsConstants.EAGAIN) {
                                throw new IOException("Credential FIFO write failed", e);
                            }
                            try {
                                Thread.sleep(20);
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IOException("Credential FIFO handoff interrupted", interrupted);
                            }
                        }
                    }
                    return;
                } catch (android.system.ErrnoException e) {
                    if (e.errno != OsConstants.ENXIO) {
                        throw new IOException("Credential FIFO handoff failed", e);
                    }
                } finally {
                    if (fd != null) {
                        try { Os.close(fd); } catch (android.system.ErrnoException ignored) { }
                    }
                }
                try {
                    Thread.sleep(40);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Credential FIFO handoff interrupted", e);
                }
            }
            throw new IOException("Tunnel Client did not open its credential FIFO");
        } finally {
            java.util.Arrays.fill(bytes, (byte) 0);
        }
    }

    private static void ensureSecureFile(File file) throws IOException {
        if (!file.exists()) {
            try (FileOutputStream ignored = new FileOutputStream(file, true)) { }
        }
        chmod(file, 0600, "Runtime log permissions could not be secured");
    }

    static void cleanupSecretsIfLoaded(Context context) {
        File runtimeDir = new File(context.getFilesDir(), "runtime/tunnel-client");
        if (RuntimeHealthProbe.isReady(new File(runtimeDir, "health.url"))) cleanupSecretFiles(runtimeDir);
    }

    static void cleanupSecretFiles(File runtimeDir) {
        if (runtimeDir == null) return;
        new File(runtimeDir, API_KEY_FILE).delete();
        new File(runtimeDir, AUTH_HEADER_FILE).delete();
        new File(runtimeDir, DISCOVERY_AUTH_HEADER_FILE).delete();
    }

    private static void chmod(File file, int mode, String message) throws IOException {
        try {
            Os.chmod(file.getAbsolutePath(), mode);
        } catch (android.system.ErrnoException e) {
            throw new IOException(message, e);
        }
    }
}
