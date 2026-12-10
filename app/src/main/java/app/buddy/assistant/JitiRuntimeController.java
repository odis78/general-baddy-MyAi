package app.buddy.assistant;

import android.content.Context;
import android.content.SharedPreferences;
import android.system.Os;
import android.system.OsConstants;
import android.os.Build;
import android.os.Environment;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import app.jiti.controlcenter.core.CircuitBreaker;
import app.jiti.controlcenter.core.CommandGate;
import app.jiti.controlcenter.core.ComponentRegistry;
import app.jiti.controlcenter.core.ComponentStatus;
import app.jiti.controlcenter.core.DependencyPlanner;
import app.jiti.controlcenter.core.EmbeddedBuddyRegistry;
import app.jiti.controlcenter.core.DiagnosticEvent;
import app.jiti.controlcenter.core.ProcessIdentity;
import app.jiti.controlcenter.core.RecoveryPolicy;
import app.jiti.controlcenter.core.RuntimeSnapshot;
import app.jiti.controlcenter.core.SecretRedactor;
import app.jiti.controlcenter.storage.EventStore;

/**
 * Single JITI lifecycle owner hosted by BuddyService. It never invokes Termux,
 * never accepts shell text, and only operates on the three fixed embedded profiles.
 */
final class JitiRuntimeController {
    interface Listener {
        void onProgress(String message);
        void onFinished(boolean allReady);
    }

    private static final String PREFS = "jiti_control_center";
    private static final String AUTO_RECOVERY = "auto_recovery";
    private static final String DESIRED_RUNNING = "desired_running";
    private static final long PROFILE_WAIT_MS = 120_000L;
    private static final long MONITOR_INTERVAL_SECONDS = 60L;

    private final Context app;
    private final EventStore store;
    private final ComponentRegistry registry = EmbeddedBuddyRegistry.create();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "jiti-lifecycle-owner"));
    private final ScheduledExecutorService monitor = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "jiti-monitor"));
    private final Map<String, Process> ownedProcesses = new ConcurrentHashMap<>();
    private final Map<String, Integer> retryCounts = new ConcurrentHashMap<>();
    private final Map<String, Long> retryAfter = new ConcurrentHashMap<>();
    private final Map<String, CircuitBreaker> breakers = new ConcurrentHashMap<>();
    private final RecoveryPolicy recovery = new RecoveryPolicy(2, 30_000L, 120_000L);
    private final CommandGate commandGate;
    private volatile boolean autoRecovery;
    private volatile boolean desiredRunning;
    private volatile boolean cancelRequested;
    private volatile boolean closed;

    JitiRuntimeController(Context context) {
        app = context.getApplicationContext();
        store = new EventStore(app);
        Set<String> operations = new LinkedHashSet<>(Arrays.asList(
                "start.rea-bridge", "start.droidmcp", "start.buddy-tunnel",
                "stop.rea-bridge", "stop.droidmcp", "stop.buddy-tunnel"));
        commandGate = new CommandGate(operations);
        SharedPreferences preferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        autoRecovery = preferences.getBoolean(AUTO_RECOVERY, false);
        desiredRunning = preferences.getBoolean(DESIRED_RUNNING, false);
        monitor.scheduleWithFixedDelay(() -> {
            if (!closed) worker.execute(this::monitorCycle);
        }, MONITOR_INTERVAL_SECONDS, MONITOR_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    boolean isAutoRecoveryEnabled() { return autoRecovery; }

    void setAutoRecovery(boolean enabled) {
        autoRecovery = enabled;
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(AUTO_RECOVERY, enabled).apply();
        event("system", "AUTO_RECOVERY", enabled ? "Automatic recovery enabled by user" : "Automatic recovery disabled by user");
    }

    void startAll(Listener listener) {
        cancelRequested = false;
        desiredRunning = true;
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(DESIRED_RUNNING, true).apply();
        submit(listener, () -> {
            requireBuddyMcp();
            requireControlPlaneKey();
            progress(listener, "Проверка Buddy Linux и подготовка внутренних MCP-компонентов");
            Linux.install(app);
            try {
                ReaRuntimeInstaller.ensureHelperServers(app);
            } catch (Exception helperError) {
                record("rea-bridge", ComponentStatus.ERROR, 0,
                        "Внутренние Bridge/DroidMCP компоненты не подготовлены: " + safe(helperError));
                record("droidmcp", ComponentStatus.ERROR, 0,
                        "Внутренние Bridge/DroidMCP компоненты не подготовлены: " + safe(helperError));
            }

            boolean reaReady = false;
            if (LegacyRuntimeConflictDetector.hasLegacyReaConflict()) {
                record("rea-android", ComponentStatus.BLOCKED, 0,
                        "Legacy REA-Termux-Android health port is occupied; separate legacy tunnel is not touched and rea channel is withheld");
            } else {
                try {
                    progress(listener, "Проверка и установка REA 6.5.0, live probe 207 tools / 6 prompts");
                    ReaRuntimeInstaller.ensureReady(app, message -> progress(listener, message));
                    reaReady = ReaRuntimeInstaller.isReady(app);
                    if (!reaReady) throw new IllegalStateException("REA 6.5.0 live readiness probe did not pass");
                    record("rea-android", ComponentStatus.AVAILABLE, 0,
                            "REA runtime verified; it will be attached as channel rea to Buddy main profile");
                } catch (Exception reaError) {
                    record("rea-android", ComponentStatus.ERROR, 0,
                            "REA channel unavailable; Buddy main tunnel may start without the optional channel: " + safe(reaError));
                }
            }

            List<String> plan = DependencyPlanner.startupOrder(registry, selectedProfiles());
            boolean allReady = true;
            for (String id : plan) {
                if (closed || cancelRequested || Thread.currentThread().isInterrupted()) return false;
                if ("rea-bridge".equals(id)) {
                    allReady &= startProfile("rea-bridge", listener);
                } else if ("droidmcp".equals(id)) {
                    allReady &= startProfile("droidmcp", listener);
                } else if ("rea-android".equals(id)) {
                    if (!reaReady) event("rea-android", "OPTIONAL_CHANNEL",
                            "REA channel is unavailable; continuing with the independent Buddy main tunnel");
                } else if ("buddy-tunnel".equals(id)) {
                    allReady &= startProfile("buddy-tunnel", listener);
                }
            }
            checkAllInternal();
            return allReady;
        });
    }

    void restartAll(Listener listener) {
        cancelRequested = true;
        submit(listener, () -> {
            stopAllInternal(listener);
            return startAllInline(listener);
        });
    }

    void stopAll(Listener listener) {
        cancelRequested = true;
        desiredRunning = false;
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(DESIRED_RUNNING, false).apply();
        submit(listener, () -> {
            stopAllInternal(listener);
            return allProfilesStopped();
        });
    }

    void checkAll(Listener listener) {
        submit(listener, () -> {
            checkAllInternal();
            progress(listener, "Read-only проверка завершена. Состояния записаны в журнал JITI.");
            return allProfilesReady();
        });
    }

    private boolean startAllInline(Listener listener) throws Exception {
        cancelRequested = false;
        desiredRunning = true;
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(DESIRED_RUNNING, true).apply();
        requireBuddyMcp();
        requireControlPlaneKey();
        Linux.install(app);
        try { ReaRuntimeInstaller.ensureHelperServers(app); }
        catch (Exception e) {
            record("rea-bridge", ComponentStatus.ERROR, 0, safe(e));
            record("droidmcp", ComponentStatus.ERROR, 0, safe(e));
        }
        boolean reaReady = false;
        if (LegacyRuntimeConflictDetector.hasLegacyReaConflict()) {
            record("rea-android", ComponentStatus.BLOCKED, 0,
                    "Legacy REA-Termux-Android health port is occupied; rea channel withheld");
        } else {
            try {
                ReaRuntimeInstaller.ensureReady(app, message -> progress(listener, message));
                reaReady = ReaRuntimeInstaller.isReady(app);
            } catch (Exception e) {
                record("rea-android", ComponentStatus.ERROR, 0, "REA channel unavailable: " + safe(e));
            }
        }
        boolean ready = true;
        for (String id : DependencyPlanner.startupOrder(registry, selectedProfiles())) {
            if ("rea-bridge".equals(id) || "droidmcp".equals(id) || "buddy-tunnel".equals(id)) {
                if ("buddy-tunnel".equals(id) && !reaReady) {
                    event("rea-android", "OPTIONAL_CHANNEL", "Buddy main tunnel will start without REA channel");
                }
                ready &= startProfile(id, listener);
            }
        }
        checkAllInternal();
        return ready;
    }

    private void stopAllInternal(Listener listener) {
        List<String> order = DependencyPlanner.shutdownOrder(registry, selectedProfiles());
        for (String id : order) {
            if ("buddy-tunnel".equals(id) || "droidmcp".equals(id) || "rea-bridge".equals(id)) {
                stopProfile(id, listener);
            }
        }
        checkAllInternal();
    }

    private boolean startProfile(String id, Listener listener) {
        String directory;
        String configName;
        int expectedTools;
        String operation;
        if ("rea-bridge".equals(id)) {
            directory = "bridge-tunnel"; configName = "stdio-mcp.yaml"; expectedTools = 6; operation = "start.rea-bridge";
            if (LegacyRuntimeConflictDetector.hasLegacyBridgeConflict()) {
                record(id, ComponentStatus.BLOCKED, 0, "Legacy Bridge health port 18080 is occupied; no duplicate process started");
                return false;
            }
        } else if ("droidmcp".equals(id)) {
            directory = "droidmcp-tunnel"; configName = "stdio-mcp.yaml"; expectedTools = 5; operation = "start.droidmcp";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                record(id, ComponentStatus.BLOCKED, 0, "Android All files access permission is required for read-only DroidMCP");
                return false;
            }
            if (LegacyRuntimeConflictDetector.hasLegacyDroidMcpConflict()) {
                record(id, ComponentStatus.BLOCKED, 0, "Legacy DroidMCP port is occupied; no duplicate process started");
                return false;
            }
        } else if ("buddy-tunnel".equals(id)) {
            directory = "tunnel-client"; configName = "buddy-myai.yaml"; expectedTools = (ReaRuntimeInstaller.isReady(app) && !LegacyRuntimeConflictDetector.hasLegacyReaConflict()) ? 207 : 0;
            operation = "start.buddy-tunnel";
            if (LegacyRuntimeConflictDetector.hasLegacyBuddyConflict()) {
                record(id, ComponentStatus.BLOCKED, 0, "A legacy Buddy tunnel port is occupied; no duplicate process started");
                return false;
            }
        } else {
            record(id, ComponentStatus.BLOCKED, 0, "Unknown fixed profile operation");
            return false;
        }

        File runtimeDir = new File(app.getFilesDir(), "runtime/" + directory);
        File config = new File(runtimeDir, configName);
        RuntimeSnapshot before = store.snapshot(id);
        if (before != null && before.status == ComponentStatus.READY) return true;
        if (readOwnedIdentity(runtimeDir, config) != null) {
            boolean ready = awaitReady(id, runtimeDir, expectedTools, listener);
            if (!ready) {
                record(id, ComponentStatus.NOT_READY, readPid(runtimeDir),
                        "Existing verified process retained; no duplicate start attempted. " + profileDiagnostics(runtimeDir));
                breakers.computeIfAbsent(id, key -> new CircuitBreaker(2, 120_000L))
                        .recordFailure("readiness-not-confirmed", System.currentTimeMillis());
            }
            return ready;
        }
        if (readPid(runtimeDir) > 0) {
            record(id, ComponentStatus.BLOCKED, readPid(runtimeDir), "PID marker exists but exact process identity could not be verified; refusing duplicate start");
            return false;
        }
        boolean contract;
        try {
            contract = RuntimeBinaryLocator.locate(app).isFile() && runtimeDir.isAbsolute();
        } catch (Exception error) {
            record(id, ComponentStatus.ERROR, 0, "Pinned Tunnel Client binary unavailable: " + safe(error));
            return false;
        }
        if (!commandGate.mayExecute(operation, contract, true, true)) {
            record(id, ComponentStatus.BLOCKED, 0, "JITI CommandGate denied the fixed start operation");
            return false;
        }
        try {
            progress(listener, "Запуск " + id + " по фиксированному профилю");
            record(id, ComponentStatus.STARTING, 0, "Fixed profile launch requested");
            Process process;
            if ("rea-bridge".equals(id)) process = RuntimeProcessLauncher.startBridgeConfigured(app);
            else if ("droidmcp".equals(id)) process = RuntimeProcessLauncher.startDroidMcpConfigured(app);
            else process = RuntimeProcessLauncher.startConfigured(app);
            ownedProcesses.put(id, process);
            boolean ready = awaitReady(id, runtimeDir, expectedTools, listener);
            if (ready) {
                breakers.computeIfAbsent(id, key -> new CircuitBreaker(2, 120_000L)).recordSuccess();
                retryCounts.remove(id);
                retryAfter.remove(id);
            } else {
                record(id, process.isAlive() ? ComponentStatus.NOT_READY : ComponentStatus.ERROR,
                        readPid(runtimeDir), "Process started but full health/MCP/remote-delivery readiness was not confirmed. "
                                + profileDiagnostics(runtimeDir));
                breakers.computeIfAbsent(id, key -> new CircuitBreaker(2, 120_000L))
                        .recordFailure("readiness-not-confirmed", System.currentTimeMillis());
            }
            return ready;
        } catch (Exception error) {
            record(id, ComponentStatus.ERROR, readPid(runtimeDir), safe(error));
            breakers.computeIfAbsent(id, key -> new CircuitBreaker(2, 120_000L))
                    .recordFailure(error.getClass().getSimpleName(), System.currentTimeMillis());
            return false;
        }
    }

    private boolean awaitReady(String id, File runtimeDir, int expectedTools, Listener listener) {
        File health = new File(runtimeDir, "health.url");
        long deadline = System.currentTimeMillis() + PROFILE_WAIT_MS;
        while (!closed && !cancelRequested && System.currentTimeMillis() < deadline) {
            Process process = ownedProcesses.get(id);
            if (process != null && !process.isAlive()) {
                record(id, ComponentStatus.ERROR, readPid(runtimeDir), "Tunnel Client process exited before READY");
                return false;
            }
            if (RuntimeHealthProbe.isReady(health)
                    && RuntimeHealthProbe.isMcpDiscovered(health, expectedTools)
                    && RuntimeHealthProbe.isRemoteConnected(health, expectedTools)) {
                record(id, ComponentStatus.READY, readPid(runtimeDir), SecretRedactor.redact(RuntimeHealthProbe.diagnostics(health)));
                return true;
            }
            record(id, ComponentStatus.RUNNING, readPid(runtimeDir), "Waiting for dynamic health URL, complete MCP discovery and accepted remote delivery");
            progress(listener, id + ": ожидание health/MCP/Control Plane подтверждения");
            try { Thread.sleep(1000); }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private void stopProfile(String id, Listener listener) {
        String directory;
        String configName;
        String operation;
        if ("buddy-tunnel".equals(id)) {
            directory = "tunnel-client"; configName = "buddy-myai.yaml"; operation = "stop.buddy-tunnel";
        } else if ("droidmcp".equals(id)) {
            directory = "droidmcp-tunnel"; configName = "stdio-mcp.yaml"; operation = "stop.droidmcp";
        } else if ("rea-bridge".equals(id)) {
            directory = "bridge-tunnel"; configName = "stdio-mcp.yaml"; operation = "stop.rea-bridge";
        } else return;

        File runtimeDir = new File(app.getFilesDir(), "runtime/" + directory);
        File config = new File(runtimeDir, configName);
        int pid = readPid(runtimeDir);
        if (pid <= 0) {
            try {
                ProcessIdentity adopted = RuntimeProcessLauncher.adoptOrphanedSupervisor(
                        RuntimeBinaryLocator.locate(app), config, runtimeDir);
                if (adopted != null) pid = adopted.pid;
            } catch (Exception error) {
                record(id, ComponentStatus.BLOCKED, 0, "Unmarked process could not be safely adopted: " + safe(error));
                return;
            }
        }
        if (pid <= 0) {
            record(id, ComponentStatus.STOPPED, 0, "No owned or matching orphaned process");
            return;
        }
        ProcessIdentity identity = readOwnedIdentity(runtimeDir, config);
        if (identity == null) {
            record(id, ComponentStatus.BLOCKED, pid, "Process identity mismatch; refusing to signal or delete PID marker");
            return;
        }
        if (!commandGate.mayExecute(operation, true, true, true)) {
            record(id, ComponentStatus.BLOCKED, pid, "JITI CommandGate denied the fixed stop operation");
            return;
        }
        try {
            progress(listener, "Остановка " + id + " с повторной проверкой process identity");
            Os.kill(identity.pid, OsConstants.SIGTERM);
            if (!waitForExit(runtimeDir, config, identity, 5000)) {
                ProcessIdentity stillOwned = readOwnedIdentity(runtimeDir, config);
                if (stillOwned == null || !identity.matchesStable(stillOwned.pid, stillOwned.startTime,
                        stillOwned.executable, config.getAbsolutePath())) {
                    record(id, ComponentStatus.BLOCKED, pid, "PID identity changed or became unverifiable during stop; no further signal sent");
                    return;
                }
                Os.kill(identity.pid, OsConstants.SIGKILL);
                if (!waitForExit(runtimeDir, config, identity, 2000)) {
                    record(id, ComponentStatus.ERROR, pid, "Owned process did not exit after SIGKILL; identity markers retained");
                    return;
                }
            }
            ownedProcesses.remove(id);
            new File(runtimeDir, "buddy-supervisor.pid").delete();
            new File(runtimeDir, "buddy-supervisor.identity").delete();
            record(id, ComponentStatus.STOPPED, 0, "Owned Tunnel Client process stopped and identity markers cleared");
        } catch (Exception error) {
            record(id, ComponentStatus.ERROR, pid, "Safe stop failed: " + safe(error));
        }
    }

    private boolean waitForExit(File runtimeDir, File config, ProcessIdentity expected, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        File procDirectory = new File("/proc/" + expected.pid);
        while (System.currentTimeMillis() < deadline) {
            if (!procDirectory.exists()) return true;
            ProcessIdentity current = readOwnedIdentity(runtimeDir, config);
            if (current == null || !expected.matchesStable(current.pid, current.startTime,
                    current.executable, config.getAbsolutePath())) return false;
            try { Thread.sleep(100); }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !procDirectory.exists();
    }

    private ProcessIdentity readOwnedIdentity(File runtimeDir, File config) {
        File pidFile = new File(runtimeDir, "buddy-supervisor.pid");
        File identityFile = new File(runtimeDir, "buddy-supervisor.identity");
        if (!pidFile.isFile() || !identityFile.isFile() || config == null) return null;
        try {
            List<String> identityLines = Files.readAllLines(identityFile.toPath(), StandardCharsets.UTF_8);
            int pid = readPid(runtimeDir);
            if (identityLines.size() < 4 || pid <= 0 || Integer.parseInt(identityLines.get(0)) != pid
                    || !config.getAbsolutePath().equals(identityLines.get(3))) return null;
            File proc = new File("/proc/" + pid);
            if (!proc.isDirectory()) return null;
            String cmdline = new String(Files.readAllBytes(new File(proc, "cmdline").toPath()), StandardCharsets.UTF_8);
            String[] args = cmdline.split("\\u0000", -1);
            String expectedBinary = RuntimeBinaryLocator.locate(app).getAbsolutePath();
            if (args.length < 4 || !expectedBinary.equals(args[0]) || !"run".equals(args[1])
                    || !"--config".equals(args[2]) || !config.getAbsolutePath().equals(args[3])) return null;
            String startTime = processStartTime(proc);
            String executable = new File(proc, "exe").getCanonicalPath();
            if (!processUidMatches(proc, android.os.Process.myUid())) return null;
            ProcessIdentity actual = new ProcessIdentity(pid, startTime, executable, cmdline);
            return actual.matchesStable(pid, identityLines.get(1), identityLines.get(2),
                    config.getAbsolutePath()) ? actual : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private boolean processUidMatches(File processDirectory, int expectedUid) throws Exception {
        try (BufferedReader reader = new BufferedReader(new FileReader(new File(processDirectory, "status")))) {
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

    private String processStartTime(File processDirectory) throws Exception {
        String stat = new String(Files.readAllBytes(new File(processDirectory, "stat").toPath()), StandardCharsets.US_ASCII);
        int close = stat.lastIndexOf(')');
        if (close < 0 || close + 2 >= stat.length()) throw new IllegalStateException("Malformed process stat");
        String[] fields = stat.substring(close + 2).trim().split("\\s+");
        if (fields.length <= 19) throw new IllegalStateException("Process start time missing");
        return fields[19];
    }

    private int readPid(File runtimeDir) {
        File pidFile = new File(runtimeDir, "buddy-supervisor.pid");
        if (!pidFile.isFile()) return 0;
        try (BufferedReader reader = new BufferedReader(new FileReader(pidFile))) {
            String value = reader.readLine();
            int pid = value == null ? 0 : Integer.parseInt(value.trim());
            return pid > 0 ? pid : 0;
        } catch (Exception ignored) { return 0; }
    }

    private String profileDiagnostics(File runtimeDir) {
        return SecretRedactor.redact(RuntimeHealthProbe.diagnostics(new File(runtimeDir, "health.url")));
    }

    private void checkAllInternal() {
        boolean mcp = RuntimeHealthProbe.isBuddyMcpAvailable(app);
        record("buddy-mcp", mcp ? ComponentStatus.READY : ComponentStatus.NOT_READY, 0,
                mcp ? "Authenticated Buddy MCP initialize/tools/list/ping passed on port 8766"
                        : "Authenticated Buddy MCP probe did not pass");
        record("buddy-linux", Linux.installed(app) ? ComponentStatus.AVAILABLE : ComponentStatus.UNAVAILABLE,
                0, Linux.installed(app) ? "Buddy Alpine/PRoot installed" : "Buddy Alpine/PRoot not installed");
        checkProfileState("rea-bridge", "bridge-tunnel", "stdio-mcp.yaml", 6);
        checkProfileState("droidmcp", "droidmcp-tunnel", "stdio-mcp.yaml", 5);
        checkProfileState("buddy-tunnel", "tunnel-client", "buddy-myai.yaml",
                (ReaRuntimeInstaller.isReady(app) && !LegacyRuntimeConflictDetector.hasLegacyReaConflict()) ? 207 : 0);
        if (ReaRuntimeInstaller.isReady(app)
                && store.snapshot("buddy-tunnel") != null
                && store.snapshot("buddy-tunnel").status == ComponentStatus.READY) {
            record("rea-android", ComponentStatus.READY, 0, "REA channel is included in Buddy main profile");
        }
    }

    private void checkProfileState(String id, String directory, String configName, int expectedTools) {
        File runtimeDir = new File(app.getFilesDir(), "runtime/" + directory);
        File config = new File(runtimeDir, configName);
        int pid = readPid(runtimeDir);
        if (!runtimeDir.isDirectory() || !config.isFile()) {
            record(id, ComponentStatus.UNAVAILABLE, 0, "Profile is not installed");
            return;
        }
        if (pid <= 0) {
            try {
                ProcessIdentity orphan = RuntimeProcessLauncher.findAnyMatchingProcess(
                        RuntimeBinaryLocator.locate(app), config, new File("/proc"));
                if (orphan != null) {
                    record(id, ComponentStatus.BLOCKED, orphan.pid,
                            "Exact same-UID Tunnel Client process found without a trusted PID marker; stop/start will adopt identity first");
                    return;
                }
            } catch (Exception error) {
                record(id, ComponentStatus.BLOCKED, 0, "Could not safely inspect unmarked process: " + safe(error));
                return;
            }
            record(id, ComponentStatus.STOPPED, 0, "No PID marker or matching orphaned process");
            return;
        }
        if (readOwnedIdentity(runtimeDir, config) == null) {
            record(id, ComponentStatus.BLOCKED, pid, "PID or process identity could not be verified");
            return;
        }
        File health = new File(runtimeDir, "health.url");
        if (!RuntimeHealthProbe.isReady(health)) {
            record(id, ComponentStatus.RUNNING, pid, "Process identity confirmed; dynamic health endpoint not ready");
        } else if (!RuntimeHealthProbe.isMcpDiscovered(health, expectedTools)) {
            record(id, ComponentStatus.NOT_READY, pid, "Health ready; MCP discovery incomplete");
        } else if (!RuntimeHealthProbe.isRemoteConnected(health, expectedTools)) {
            record(id, ComponentStatus.NOT_READY, pid, "Health and MCP discovery passed; remote accepted delivery not confirmed. " + SecretRedactor.redact(RuntimeHealthProbe.diagnostics(health)));
        } else {
            record(id, ComponentStatus.READY, pid, SecretRedactor.redact(RuntimeHealthProbe.diagnostics(health)));
        }
    }

    private void monitorCycle() {
        if (closed || !desiredRunning || cancelRequested) return;
        checkAllInternal();
        if (!autoRecovery) return;
        for (String id : Arrays.asList("rea-bridge", "droidmcp", "buddy-tunnel")) {
            RuntimeSnapshot snapshot = store.snapshot(id);
            if (snapshot == null || snapshot.status == ComponentStatus.READY
                    || snapshot.status == ComponentStatus.BLOCKED || snapshot.status == ComponentStatus.UNAVAILABLE) continue;
            if (!Secrets.has(app, "tunnel_control_plane_api_key")) continue;
            int attempts = retryCounts.containsKey(id) ? retryCounts.get(id) : 0;
            String failure = snapshot.detail == null ? "" : snapshot.detail.toLowerCase(java.util.Locale.ROOT);
            RecoveryPolicy.ErrorClass error;
            if (failure.contains("401") || failure.contains("403") || failure.contains("unauthorized")
                    || failure.contains("authentication") || failure.contains("credential")) {
                error = RecoveryPolicy.ErrorClass.AUTHENTICATION;
            } else if (failure.contains("permission") || failure.contains("access denied")) {
                error = RecoveryPolicy.ErrorClass.PERMISSION;
            } else if (failure.contains("config") || failure.contains("profile")) {
                error = RecoveryPolicy.ErrorClass.CONFIGURATION;
            } else {
                error = snapshot.status == ComponentStatus.ERROR
                        ? RecoveryPolicy.ErrorClass.TRANSIENT : RecoveryPolicy.ErrorClass.READINESS_FAILED;
            }
            RecoveryPolicy.Decision decision = recovery.decide(error, attempts);
            long now = System.currentTimeMillis();
            long next = retryAfter.containsKey(id) ? retryAfter.get(id) : 0L;
            CircuitBreaker breaker = breakers.computeIfAbsent(id, key -> new CircuitBreaker(2, 120_000L));
            if (!decision.retry || now < next || !breaker.mayProbe(now)) continue;
            retryCounts.put(id, attempts + 1);
            retryAfter.put(id, now + decision.delayMillis);
            startProfile(id, null);
        }
    }

    private void requireBuddyMcp() throws Exception {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            if (BuddyService.get() != null && RuntimeHealthProbe.isBuddyMcpAvailable(app)) return;
            Thread.sleep(250);
        }
        throw new IllegalStateException("Buddy Accessibility/MCP host is not ready on 127.0.0.1:8766");
    }

    private void requireControlPlaneKey() {
        String key = Secrets.get(app, "tunnel_control_plane_api_key");
        if (key == null || key.trim().isEmpty()) throw new IllegalStateException("Control Plane API Key is missing");
    }

    private Set<String> selectedProfiles() {
        return new LinkedHashSet<>(Arrays.asList("rea-bridge", "droidmcp", "rea-android", "buddy-tunnel"));
    }

    private void record(String id, ComponentStatus status, int pid, String detail) {
        long now = System.currentTimeMillis();
        store.saveSnapshot(new RuntimeSnapshot(id, status, now, pid, retryCounts.containsKey(id) ? retryCounts.get(id) : 0,
                0, detail));
        event(id, status.name(), detail);
    }

    private void event(String id, String type, String message) {
        store.append(new DiagnosticEvent(System.currentTimeMillis(), id, type, SecretRedactor.redact(message)));
    }

    private void progress(Listener listener, String message) {
        if (listener != null) listener.onProgress(SecretRedactor.redact(message));
    }

    private String safe(Exception error) {
        return SecretRedactor.redact(error.getClass().getSimpleName()
                + (error.getMessage() == null ? "" : ": " + error.getMessage()));
    }

    private boolean allProfilesStopped() {
        for (String id : Arrays.asList("rea-bridge", "droidmcp", "buddy-tunnel")) {
            RuntimeSnapshot snapshot = store.snapshot(id);
            if (snapshot == null || snapshot.status != ComponentStatus.STOPPED) return false;
        }
        return true;
    }

    private boolean allProfilesReady() {
        for (String id : Arrays.asList("rea-bridge", "droidmcp", "buddy-tunnel")) {
            RuntimeSnapshot snapshot = store.snapshot(id);
            if (snapshot == null || snapshot.status != ComponentStatus.READY) return false;
        }
        return true;
    }

    private void submit(Listener listener, Work work) {
        if (closed) {
            if (listener != null) listener.onFinished(false);
            return;
        }
        worker.execute(() -> {
            boolean result = false;
            try { result = work.run(); }
            catch (Exception error) {
                event("system", "ERROR", safe(error));
                progress(listener, safe(error));
            } finally {
                if (listener != null) listener.onFinished(result);
            }
        });
    }

    private interface Work { boolean run() throws Exception; }

    void shutdown() {
        if (closed) return;
        closed = true;
        cancelRequested = true;
        monitor.shutdownNow();
        worker.shutdownNow();
        Thread cleanup = new Thread(this::signalAllOwnedForShutdown, "jiti-shutdown");
        cleanup.setDaemon(false);
        cleanup.start();
    }

    /** Fast best-effort SIGTERM only; no waits or force-kills on Android's service-destroy path. */
    private void signalAllOwnedForShutdown() {
        List<String> order = DependencyPlanner.shutdownOrder(registry, selectedProfiles());
        for (String id : order) {
            String directory;
            String configName;
            if ("buddy-tunnel".equals(id)) {
                directory = "tunnel-client"; configName = "buddy-myai.yaml";
            } else if ("droidmcp".equals(id)) {
                directory = "droidmcp-tunnel"; configName = "stdio-mcp.yaml";
            } else if ("rea-bridge".equals(id)) {
                directory = "bridge-tunnel"; configName = "stdio-mcp.yaml";
            } else continue;
            File runtimeDir = new File(app.getFilesDir(), "runtime/" + directory);
            ProcessIdentity identity = readOwnedIdentity(runtimeDir, new File(runtimeDir, configName));
            if (identity == null) continue;
            try { Os.kill(identity.pid, OsConstants.SIGTERM); }
            catch (Exception ignored) { }
        }
    }
}
