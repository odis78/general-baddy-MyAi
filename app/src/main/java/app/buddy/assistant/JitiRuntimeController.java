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
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;

import app.jiti.controlcenter.core.CircuitBreaker;
import app.jiti.controlcenter.core.CommandGate;
import app.jiti.controlcenter.core.ComponentRegistry;
import app.jiti.controlcenter.core.ComponentStatus;
import app.jiti.controlcenter.core.DependencyPlanner;
import app.jiti.controlcenter.core.EmbeddedBuddyRegistry;
import app.jiti.controlcenter.core.InFlightGate;
import app.jiti.controlcenter.core.DiagnosticEvent;
import app.jiti.controlcenter.core.ProcessIdentity;
import app.jiti.controlcenter.core.RecoveryPolicy;
import app.jiti.controlcenter.core.RuntimeSnapshot;
import app.jiti.controlcenter.core.SecretRedactor;
import app.jiti.controlcenter.storage.EventStore;

/**
 * Single process-wide JITI lifecycle owner hosted by BuddyApp. It never invokes Termux,
 * never accepts shell text, and only operates on the three fixed embedded profiles.
 */
public final class JitiRuntimeController {
    public interface Listener {
        void onProgress(String message);
        void onFinished(boolean allReady);
    }

    /** Narrow injection seam for deterministic tests of the real unified-start orchestration. */
    interface StartupHooks {
        void requireBuddyMcp() throws Exception;
        void requireControlPlaneKey();
        void installLinux() throws Exception;
        boolean isReaEnabled();
        boolean hasLegacyReaConflict();
        void ensureReaReady(StartupProgress progress) throws Exception;
        boolean isReaReady();
        void ensureHelperNodeRuntime() throws Exception;
        void ensureHelperServers() throws Exception;
        boolean startProfile(String id, Listener listener);
        void checkAllInternal();
    }

    interface StartupProgress {
        void onProgress(String message);
    }

    private static final String PREFS = "jiti_control_center";
    private static final String AUTO_RECOVERY = "auto_recovery";
    // Recovery is opt-in. A fresh install must never enable background process recovery by default.
    static final boolean DEFAULT_AUTO_RECOVERY = false;
    private static final String DESIRED_RUNNING = "desired_running";
    private static final String DESIRED_PROFILE_PREFIX = "desired_profile.";
    private static final long PROFILE_WAIT_MS = 120_000L;

    /**
     * Boot recovery is opt-in and resumes only profiles the user previously selected.
     * The receiver starts the monitor only; process ownership remains in this controller.
     */
    static boolean shouldResumeAfterBoot(Context context) {
        SharedPreferences preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean desiredRunning = preferences.getBoolean(DESIRED_RUNNING, false);
        boolean buddy = preferences.getBoolean(DESIRED_PROFILE_PREFIX + "buddy-tunnel", desiredRunning);
        boolean bridge = preferences.getBoolean(DESIRED_PROFILE_PREFIX + "rea-bridge", desiredRunning);
        boolean droid = preferences.getBoolean(DESIRED_PROFILE_PREFIX + "droidmcp", desiredRunning);
        return shouldResumeAfterBoot(preferences.getBoolean(AUTO_RECOVERY, DEFAULT_AUTO_RECOVERY),
                buddy, bridge, droid);
    }

    static boolean shouldResumeAfterBoot(boolean autoRecovery, boolean buddy,
                                         boolean bridge, boolean droid) {
        return autoRecovery && (buddy || bridge || droid);
    }

    private final Context app;
    private final EventStore store;
    private final StartupHooks startupHooks;
    private final ComponentRegistry registry = EmbeddedBuddyRegistry.create();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "jiti-lifecycle-owner"));
    private final InFlightGate operationGate = new InFlightGate();
    private final AtomicLong cancellationEpoch = new AtomicLong();
    private volatile long activeOperationEpoch;
    private volatile Thread activeWorkerThread;
    private volatile String activeWorkerKind;
    private final Map<String, Process> ownedProcesses = new ConcurrentHashMap<>();
    private final Map<String, Integer> retryCounts = new ConcurrentHashMap<>();
    private final Map<String, Long> retryAfter = new ConcurrentHashMap<>();
    private final Map<String, CircuitBreaker> breakers = new ConcurrentHashMap<>();
    // Transient outages remain recoverable for the lifetime of a desired profile.
    // CircuitBreaker bounds probe frequency; a finite attempt budget would permanently
    // disable recovery after two failures even when the network later returns.
    private final RecoveryPolicy recovery = new RecoveryPolicy(0, 30_000L, 300_000L);
    private final CommandGate commandGate;
    private volatile boolean autoRecovery;
    private volatile boolean desiredRunning;
    private volatile boolean closed;

    JitiRuntimeController(Context context) {
        this(context, null);
    }

    JitiRuntimeController(Context context, StartupHooks startupHooks) {
        app = context.getApplicationContext();
        store = new EventStore(app);
        Set<String> operations = new LinkedHashSet<>(Arrays.asList(
                "start.rea-bridge", "start.droidmcp", "start.buddy-tunnel",
                "stop.rea-bridge", "stop.droidmcp", "stop.buddy-tunnel"));
        commandGate = new CommandGate(operations);
        SharedPreferences preferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        autoRecovery = preferences.getBoolean(AUTO_RECOVERY, DEFAULT_AUTO_RECOVERY);
        desiredRunning = preferences.getBoolean(DESIRED_RUNNING, false);
        this.startupHooks = startupHooks == null ? new ProductionStartupHooks() : startupHooks;
    }

    public boolean isAutoRecoveryEnabled() { return autoRecovery; }

    public void setAutoRecovery(boolean enabled) {
        autoRecovery = enabled;
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(AUTO_RECOVERY, enabled).apply();
        try {
            worker.execute(() -> event("system", "AUTO_RECOVERY", enabled
                    ? "Automatic recovery enabled by user" : "Automatic recovery disabled by user"));
        } catch (RuntimeException ignored) { }
    }

    public void startAll(Listener listener) {
        submitStart(listener, () -> {
            if (operationCancelled()) return false;
            desiredRunning = true;
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(DESIRED_RUNNING, true).apply();
            clearProfileDesiredOverrides();
            return runStartSequence(listener);
        });
    }

    public void restartAll(Listener listener, boolean userConfirmed) {
        if (!userConfirmed) {
            submit(listener, () -> {
                record("system", ComponentStatus.BLOCKED, 0, "Restart all requires explicit user confirmation");
                return false;
            });
            return;
        }
        submitStop(listener, false, () -> {
            try {
                requireBuddyMcp();
                requireControlPlaneKey();
                RuntimeBinaryLocator.locate(app);
            } catch (Exception prerequisiteFailure) {
                throw prerequisiteFailure;
            }
            stopAllInternal(listener, userConfirmed);
            if (!allProfilesStopped()) {
                event("system", "RESTART_BLOCKED", "Restart aborted because one or more owned profiles did not stop cleanly");
                progress(listener, "Перезапуск отменён: не все процессы подтвердили безопасную остановку.");
                return false;
            }
            return startAllInline(listener);
        });
    }

    public void stopAll(Listener listener, boolean userConfirmed) {
        if (!userConfirmed) {
            submit(listener, () -> {
                record("system", ComponentStatus.BLOCKED, 0, "Stop all requires explicit user confirmation");
                return false;
            });
            return;
        }
        submitStop(listener, true, () -> {
            desiredRunning = false;
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(DESIRED_RUNNING, false).apply();
            clearProfileDesiredOverrides();
            stopAllInternal(listener, userConfirmed);
            return allProfilesStopped();
        });
    }

    public void startBuddyTunnel(Listener listener) {
        submitStart(listener, () -> {
            if (operationCancelled()) return false;
            requireBuddyMcp();
            requireControlPlaneKey();
            if (!Linux.installed(app)) throw new IllegalStateException("Buddy Linux/PRoot is not installed");
            RuntimeBinaryLocator.locate(app);
            setProfileDesired("buddy-tunnel", true);
            return startProfile("buddy-tunnel", listener);
        });
    }

    public void stopBuddyTunnel(Listener listener, boolean userConfirmed) {
        if (!userConfirmed) {
            submit(listener, () -> {
                record("buddy-tunnel", ComponentStatus.BLOCKED, readPid(
                        new File(app.getFilesDir(), "runtime/tunnel-client")),
                        "Buddy tunnel stop requires explicit user confirmation");
                return false;
            });
            return;
        }
        submitStop(listener, false, () -> {
            setProfileDesired("buddy-tunnel", false);
            stopProfile("buddy-tunnel", listener, true);
            RuntimeSnapshot snapshot = store.snapshot("buddy-tunnel");
            return snapshot != null && snapshot.status == ComponentStatus.STOPPED;
        });
    }

    public void restartProfile(String id, Listener listener, boolean userConfirmed) {
        if (!userConfirmed || !("buddy-tunnel".equals(id) || "rea-bridge".equals(id) || "droidmcp".equals(id))) {
            submit(listener, () -> {
                record(id == null ? "system" : id, ComponentStatus.BLOCKED, 0,
                        "Restart requires explicit confirmation and one of the three fixed embedded profiles");
                return false;
            });
            return;
        }
        submitStop(listener, false, () -> {
            if (operationCancelled()) return false;
            if ("droidmcp".equals(id) && !isBridgeLiveReady()) {
                record(id, ComponentStatus.BLOCKED, 0,
                        "DroidMCP restart withheld; REA Bridge must confirm full READY before the existing process is stopped");
                return false;
            }
            requireBuddyMcp();
            requireControlPlaneKey();
            if (!Linux.installed(app)) throw new IllegalStateException("Buddy Linux/PRoot is not installed");
            RuntimeBinaryLocator.locate(app);
            setProfileDesired(id, true);
            stopProfile(id, listener, true);
            if (operationCancelled()) return false;
            RuntimeSnapshot stopped = store.snapshot(id);
            if (stopped == null || stopped.status != ComponentStatus.STOPPED) {
                progress(listener, "Перезапуск отменён: безопасная остановка профиля не подтверждена.");
                return false;
            }
            return startProfile(id, listener);
        });
    }

    public void checkAll(Listener listener) {
        submitMonitor(listener, () -> {
            checkAllInternal();
            progress(listener, "Read-only проверка завершена. Состояния записаны в журнал JITI.");
            return allProfilesReady();
        });
    }

    /** Called only by the user-started foreground monitor; the controller remains the sole process/recovery owner. */
    public void monitorNow(Listener listener) {
        submitMonitor(listener, () -> {
            monitorCycle();
            return allProfilesReady();
        });
    }

    private boolean startAllInline(Listener listener) throws Exception {
        if (operationCancelled()) return false;
        desiredRunning = true;
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(DESIRED_RUNNING, true).apply();
        clearProfileDesiredOverrides();
        return runStartSequence(listener);
    }

    private boolean runStartSequence(Listener listener) throws Exception {
        event("system", "START_SEQUENCE_BEGIN", "Unified infrastructure startup requested");
        boolean ready = false;
        try {
            ready = startAllSequence(listener);
            return ready;
        } catch (Exception error) {
            if (!operationCancelled()) event("system", "START_SEQUENCE_FAILED", safe(error));
            throw error;
        } finally {
            String outcome = ready ? "START_SEQUENCE_FINISHED"
                    : operationCancelled() ? "START_SEQUENCE_CANCELLED" : "START_SEQUENCE_FAILED";
            event("system", outcome,
                    ready ? "All required readiness contracts passed"
                            : operationCancelled() ? "Startup sequence cancelled by a newer lifecycle request"
                            : "Sequence ended without full readiness; inspect stage and component evidence");
        }
    }

    /**
     * Starts the independent Buddy tunnel first. REA is optional and is prepared only
     * after the main path has had a chance to become available. If REA becomes ready,
     * startProfile reconciles the active profile and performs a verified single-process
     * restart only when its configured channel set differs from the desired set.
     */
    private boolean startAllSequence(Listener listener) throws Exception {
        stage(listener, "buddy-mcp", "Проверка живого Buddy MCP и Accessibility host");
        startupHooks.requireBuddyMcp();
        stage(listener, "control-plane-key", "Проверка Control Plane API Key");
        startupHooks.requireControlPlaneKey();
        stage(listener, "buddy-linux", "Проверка и подготовка Buddy Linux / Alpine / PRoot");
        startupHooks.installLinux();
        if (operationCancelled()) return false;

        // The primary Buddy connection must not wait for REA downloads, DNS, or source recovery.
        stage(listener, "buddy-tunnel", "Запуск основного Buddy Tunnel и ожидание полного health / delivery readiness");
        boolean allReady = startupHooks.startProfile("buddy-tunnel", listener);
        if (operationCancelled()) return false;
        // Preserve the audited startup order: main Buddy tunnel, REA runtime,
        // pinned shared Node.js/helper payloads, Bridge, then DroidMCP.
        stage(listener, "rea-android", "Проверка REA 6.5.0 runtime и live-каталога 207 tools / 6 prompts");
        boolean reaReady = false;
        boolean reaEnabled = startupHooks.isReaEnabled();
        String reaFailureDetail = null;
        if (!reaEnabled) {
            record("rea-android", ComponentStatus.STOPPED, 0,
                    "Optional REA channel is disabled; the Buddy main tunnel runs independently");
        } else if (startupHooks.hasLegacyReaConflict()) {
            record("rea-android", ComponentStatus.BLOCKED, 0,
                    "Legacy REA-Termux-Android health port is occupied; separate legacy tunnel is not touched and rea channel is withheld");
            allReady = false;
        } else {
            try {
                record("rea-android", ComponentStatus.STARTING, 0,
                        "Preparing pinned REA 6.5.0 runtime; live probe requires 207 tools and 6 prompts");
                progress(listener, "Проверка и установка REA 6.5.0, live probe 207 tools / 6 prompts");
                startupHooks.ensureReaReady(message -> progress(listener, message));
                reaReady = startupHooks.isReaReady();
                if (!reaReady) throw new IllegalStateException("REA 6.5.0 live readiness probe did not pass");
                record("rea-android", ComponentStatus.AVAILABLE, 0,
                        "REA runtime verified; reconciling optional channel rea in the existing Buddy main profile");
            } catch (Exception reaError) {
                if (operationCancelled()) return false;
                reaFailureDetail = "REA channel unavailable; Buddy main tunnel remains independent: " + safe(reaError);
                record("rea-android", ComponentStatus.ERROR, 0, reaFailureDetail);
                allReady = false;
            }
        }

        if (operationCancelled()) return false;

        // Shared helper preparation remains after the REA bootstrap, as required by
        // the audited dependency sequence. Each dependent service gets a visible STARTING state.
        boolean helpersReady = true;
        String helperFailureDetail = null;
        try {
            stage(listener, "helper-runtime", "Подготовка общего pinned Node.js runtime и проверка payload Bridge / DroidMCP");
            startupHooks.ensureHelperNodeRuntime();
            startupHooks.ensureHelperServers();
            event("system", "HELPER_RUNTIME_READY",
                    "Pinned Node.js and both helper MCP payloads passed installation and integrity checks");
        } catch (Exception helperError) {
            if (operationCancelled()) return false;
            helpersReady = false;
            allReady = false;
            helperFailureDetail = "Внутренние Bridge/DroidMCP компоненты не подготовлены: " + safe(helperError);
            event("system", "HELPER_RUNTIME_FAILED",
                    "Bridge and DroidMCP launches withheld because their shared prerequisite failed");
        }

        if (operationCancelled()) return false;

        // Attach the verified optional REA channel before the helper MCP profiles.
        // startProfile retains the existing identity-checked, single-process reconciliation.
        if (reaReady) {
            stage(listener, "buddy-tunnel", "Подключение проверенного REA 6.5.0 к основному Buddy tunnel");
            allReady &= startupHooks.startProfile("buddy-tunnel", listener);
        } else if (reaEnabled) {
            event("rea-android", "OPTIONAL_CHANNEL",
                    "REA channel is not attached; Buddy main tunnel continues without it");
        }

        if (operationCancelled()) return false;
        String droidBlockedDetail = null;
        if (helpersReady) {
            stage(listener, "rea-bridge", "Запуск REA Bridge 0.1.3 и проверка 6 MCP-инструментов");
            boolean bridgeReady = startupHooks.startProfile("rea-bridge", listener);
            allReady &= bridgeReady;
            if (operationCancelled()) return false;
            if (bridgeReady) {
                stage(listener, "droidmcp", "Запуск DroidMCP 0.4.0 и проверка 7 MCP-инструментов / двух корневых каталогов");
                allReady &= startupHooks.startProfile("droidmcp", listener);
            } else {
                droidBlockedDetail = "DroidMCP launch withheld: preceding REA Bridge did not confirm full readiness";
                allReady = false;
                event("droidmcp", "DEPENDENCY_BLOCKED", droidBlockedDetail);
            }
        }

        stage(listener, "final-audit", "Финальная read-only проверка всех компонентов и подтверждённых контрактов");
        startupHooks.checkAllInternal();
        // Keep prerequisite failures visible without overwriting an already healthy independent process.
        if (!helpersReady) {
            recordBlockedIfNotReady("rea-bridge", helperFailureDetail);
            recordBlockedIfNotReady("droidmcp", helperFailureDetail);
        }
        if (droidBlockedDetail != null) {
            recordBlockedIfNotReady("droidmcp", droidBlockedDetail);
        }
        if (reaFailureDetail != null) {
            record("rea-android", ComponentStatus.ERROR, 0, reaFailureDetail);
        }
        if (reaEnabled) {
            RuntimeSnapshot reaSnapshot = store.snapshot("rea-android");
            if (reaSnapshot == null || reaSnapshot.status != ComponentStatus.READY) {
                allReady = false;
            }
        }
        return allProfilesReady();
    }

    private void stopAllInternal(Listener listener, boolean userConfirmed) {
        List<String> order = DependencyPlanner.shutdownOrder(registry, selectedProfiles());
        for (String id : order) {
            if ("buddy-tunnel".equals(id) || "droidmcp".equals(id) || "rea-bridge".equals(id)) {
                stopProfile(id, listener, userConfirmed);
            }
        }
        // Keep the stop outcomes written by stopProfile. A fresh health probe here
        // could overwrite STOP_FAILED/ BLOCKED with RUNNING or READY while the
        // process is deliberately being retained for safety.
    }

    private boolean startProfile(String id, Listener listener) {
        if (operationCancelled()) return false;
        if ("droidmcp".equals(id) && !isBridgeLiveReady()) {
            record(id, ComponentStatus.BLOCKED, 0,
                    "DroidMCP launch withheld until REA Bridge confirms full READY state");
            return false;
        }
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
            directory = "droidmcp-tunnel"; configName = "stdio-mcp.yaml"; expectedTools = 7; operation = "start.droidmcp";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                record(id, ComponentStatus.BLOCKED, 0, "Android All files access permission is required for read-only DroidMCP");
                return false;
            }
            if (LegacyRuntimeConflictDetector.hasLegacyDroidMcpConflict()) {
                record(id, ComponentStatus.BLOCKED, 0, "Legacy DroidMCP port is occupied; no duplicate process started");
                return false;
            }
        } else if ("buddy-tunnel".equals(id)) {
            // The main tunnel remains READY on its own complete MCP catalog even if optional REA fails.
            // REA's exact 207-tool contract is evaluated separately in checkAllInternal().
            directory = "tunnel-client"; configName = "buddy-myai.yaml"; expectedTools = 0;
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
        boolean includeReaChannel = false;
        if ("buddy-tunnel".equals(id)) {
            boolean configuredRea = config.isFile() && profileHasReaChannel(config);
            includeReaChannel = reaChannelShouldBeAttached(configuredRea);
            if (config.isFile() && configuredRea != includeReaChannel
                    && readOwnedIdentity(runtimeDir, config) != null) {
                stopProfile(id, listener, false);
                if (readPid(runtimeDir) > 0 || readOwnedIdentity(runtimeDir, config) != null) {
                    record(id, ComponentStatus.BLOCKED, readPid(runtimeDir),
                            "Existing Buddy tunnel could not be safely stopped for optional REA channel reconciliation");
                    return false;
                }
            }
        }
        RuntimeSnapshot before = store.snapshot(id);
        // A persisted READY snapshot is only a cache. Never let it bypass live process
        // identity, health, MCP discovery and accepted-delivery checks.
        if (before != null && before.status == ComponentStatus.READY) {
            File health = new File(runtimeDir, "health.url");
            boolean identityVerified = readOwnedIdentity(runtimeDir, config) != null;
            boolean liveReady = RuntimeHealthProbe.isReady(health);
            boolean mcpDiscovered = RuntimeHealthProbe.isMcpDiscovered(health, expectedTools);
            boolean remoteAccepted = RuntimeHealthProbe.isRemoteConnected(health, expectedTools);
            if (isCachedReadySnapshotTrusted(before, identityVerified, liveReady, mcpDiscovered, remoteAccepted)) {
                return true;
            }
        }
        if (readOwnedIdentity(runtimeDir, config) != null) {
            boolean ready = awaitReady(id, runtimeDir, expectedTools, listener);
            if (operationCancelled()) return false;
            if (!ready) {
                record(id, ComponentStatus.NOT_READY, readPid(runtimeDir),
                        "Existing verified process retained; no duplicate start attempted. " + profileDiagnostics(runtimeDir));
                breakers.computeIfAbsent(id, key -> new CircuitBreaker(2, 120_000L))
                        .recordFailure("readiness-not-confirmed", System.currentTimeMillis());
            } else {
                // A previously launched process can recover without being relaunched.
                // Clear stale breaker/backoff state after a successful live readiness probe.
                breakers.computeIfAbsent(id, key -> new CircuitBreaker(2, 120_000L)).recordSuccess();
                retryCounts.remove(id);
                retryAfter.remove(id);
            }
            return ready;
        }
        int stalePid = readPid(runtimeDir);
        if (stalePid > 0 && RuntimeProcessLauncher.processDirectoryExists(new File("/proc"), stalePid)) {
            record(id, ComponentStatus.BLOCKED, stalePid,
                    "PID exists but exact process identity could not be verified; refusing to signal or duplicate-start it");
            return false;
        }
        if (stalePid > 0) {
            // The recorded PID has exited. RuntimeProcessLauncher preserves both stale
            // markers, scans /proc for an exact matching orphan, and refuses duplicates.
            event(id, "STALE_PID_MARKER",
                    "Recorded process has exited; launcher will preserve markers and verify orphan identity before relaunch");
        }
        boolean contract;
        try {
            contract = RuntimeBinaryLocator.locate(app).isFile() && runtimeDir.isAbsolute();
        } catch (Exception error) {
            record(id, ComponentStatus.ERROR, 0, "Pinned Tunnel Client binary unavailable: " + safe(error));
            breakers.computeIfAbsent(id, key -> new CircuitBreaker(2, 120_000L))
                    .recordFailure(error.getClass().getSimpleName(), System.currentTimeMillis());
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
            else process = RuntimeProcessLauncher.startConfigured(app, includeReaChannel);
            ownedProcesses.put(id, process);
            boolean ready = awaitReady(id, runtimeDir, expectedTools, listener);
            if (operationCancelled()) return false;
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
            if (operationCancelled()) return false;
            record(id, ComponentStatus.ERROR, readPid(runtimeDir), safe(error));
            breakers.computeIfAbsent(id, key -> new CircuitBreaker(2, 120_000L))
                    .recordFailure(error.getClass().getSimpleName(), System.currentTimeMillis());
            return false;
        }
    }

    static boolean isCachedReadySnapshotTrusted(RuntimeSnapshot snapshot, boolean identityVerified,
                                                  boolean liveReady, boolean mcpDiscovered,
                                                  boolean remoteAccepted) {
        return snapshot != null && snapshot.status == ComponentStatus.READY
                && identityVerified && liveReady && mcpDiscovered && remoteAccepted;
    }

    private boolean awaitReady(String id, File runtimeDir, int expectedTools, Listener listener) {
        File health = new File(runtimeDir, "health.url");
        long deadline = System.currentTimeMillis() + PROFILE_WAIT_MS;
        while (!operationCancelled() && System.currentTimeMillis() < deadline) {
            Process process = ownedProcesses.get(id);
            if (process != null && !process.isAlive()) {
                int exitCode = -1;
                try { exitCode = process.exitValue(); } catch (IllegalThreadStateException ignored) { }
                record(id, ComponentStatus.ERROR, readPid(runtimeDir), "Tunnel Client process exited before READY; exit_code="
                        + exitCode + ". " + profileDiagnostics(runtimeDir));
                return false;
            }
            if (RuntimeHealthProbe.isReady(health)) {
                if (RuntimeHealthProbe.isMcpTransportUnsupported(health)) {
                    record(id, ComponentStatus.NOT_READY, readPid(runtimeDir),
                            "Tunnel Client transport has no verified MCP initialize/discovery evidence; endpoint startup probe is not MCP readiness. "
                                    + profileDiagnostics(runtimeDir));
                    return false;
                }
                if (RuntimeHealthProbe.isMcpDiscovered(health, expectedTools)
                        && RuntimeHealthProbe.isRemoteConnected(health, expectedTools)) {
                    record(id, ComponentStatus.READY, readPid(runtimeDir), SecretRedactor.redact(RuntimeHealthProbe.diagnostics(health)));
                    return true;
                }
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

    private void stopProfile(String id, Listener listener, boolean userConfirmed) {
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
        if (!commandGate.mayExecute(operation, true, userConfirmed, true)) {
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
                record(id, ComponentStatus.ERROR, pid,
                        "Owned process did not exit after SIGTERM; SIGKILL is prohibited and identity markers are retained");
                return;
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
        while (!operationCancelled() && System.currentTimeMillis() < deadline) {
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
            File binary = RuntimeBinaryLocator.locate(app);
            ProcessIdentity actual = RuntimeProcessLauncher.readProcessIdentity(
                    proc, binary, config, android.os.Process.myUid());
            if (actual == null) return null;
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
        String health = RuntimeHealthProbe.diagnostics(new File(runtimeDir, "health.url"));
        String logTail = RuntimeProcessLauncher.readLauncherLogTail(runtimeDir, 4096);
        return SecretRedactor.redact(health
                + (logTail.isEmpty() ? "" : "; launcher_log_tail=" + logTail));
    }

    static boolean shouldAttachReaChannel(boolean enabled, boolean legacyConflict,
                                          boolean currentlyAttached, boolean runtimeReady,
                                          boolean channelReady) {
        return enabled && !legacyConflict && (runtimeReady || (currentlyAttached && channelReady));
    }

    private boolean reaChannelShouldBeAttached(boolean currentlyAttached) {
        boolean enabled = app.getSharedPreferences("runtime", Context.MODE_PRIVATE)
                .getBoolean("rea_enabled", true);
        boolean legacyConflict = LegacyRuntimeConflictDetector.hasLegacyReaConflict();
        boolean channelReady = currentlyAttached && RuntimeHealthProbe.isReaChannelReady(
                new File(app.getFilesDir(), "runtime/tunnel-client/health.url"), 207);
        boolean runtimeReady = !channelReady && ReaRuntimeInstaller.isReady(app);
        return shouldAttachReaChannel(enabled, legacyConflict, currentlyAttached, runtimeReady, channelReady);
    }

    private boolean profileHasReaChannel(File config) {
        if (config == null || !config.isFile()) return false;
        try {
            String yaml = new String(Files.readAllBytes(config.toPath()), StandardCharsets.UTF_8);
            return yaml.contains("    - channel: rea\n");
        } catch (Exception ignored) {
            return false;
        }
    }

    private void checkAllInternal() {
        RuntimeHealthProbe.BuddyMcpProbeResult mcpProbe = RuntimeHealthProbe.probeBuddyMcp(app);
        boolean mcp = mcpProbe.isReady();
        boolean mcpAuthenticated = mcpProbe.isAuthenticated();
        boolean buddyToolsReady = mcpProbe.hasCompleteBaseCatalog();
        record("buddy-mcp", mcpAuthenticated ? ComponentStatus.READY : ComponentStatus.NOT_READY, 0,
                "Buddy MCP endpoint identity and authenticated ping: " + mcpProbe.summary());
        record("buddy-mcp-auth", mcpAuthenticated ? ComponentStatus.READY : ComponentStatus.NOT_READY, 0,
                "Authenticated initialize, complete tools/list pagination and ping: " + mcpProbe.summary());
        record("buddy-tools", buddyToolsReady ? ComponentStatus.READY : ComponentStatus.NOT_READY, 0,
                "JITI base MCP tool catalog audit: " + mcpProbe.summary());
        record("buddy-linux", Linux.installed(app) ? ComponentStatus.AVAILABLE : ComponentStatus.UNAVAILABLE,
                0, Linux.installed(app) ? "Buddy Alpine/PRoot installed" : "Buddy Alpine/PRoot not installed");
        File buddyConfig = new File(app.getFilesDir(), "runtime/tunnel-client/buddy-myai.yaml");
        boolean activeReaChannel = profileHasReaChannel(buddyConfig);
        checkProfileState("rea-bridge", "bridge-tunnel", "stdio-mcp.yaml", 6);
        checkProfileState("droidmcp", "droidmcp-tunnel", "stdio-mcp.yaml", 7);
        // Judge the running tunnel by the channel actually written into its active profile,
        // not by whether this Android process has already cached REA installer verification.
        // Do not make the main Buddy tunnel depend on the optional REA catalog.
        checkProfileState("buddy-tunnel", "tunnel-client", "buddy-myai.yaml", 0);
        RuntimeSnapshot bridgeState = store.snapshot("rea-bridge");
        RuntimeSnapshot droidState = store.snapshot("droidmcp");
        if (shouldDowngradeDroidReadiness(droidState, bridgeState)) {
            record("droidmcp", ComponentStatus.NOT_READY, droidState.pid,
                    "DroidMCP process remains owned and running, but readiness is withheld until REA Bridge is READY");
        }

        boolean reaEnabled = app.getSharedPreferences("runtime", Context.MODE_PRIVATE)
                .getBoolean("rea_enabled", true);
        if (LegacyRuntimeConflictDetector.hasLegacyReaConflict()) {
            record("rea-android", ComponentStatus.BLOCKED, 0, "Legacy REA tunnel conflict; optional channel withheld");
        } else if (activeReaChannel) {
            RuntimeSnapshot buddy = store.snapshot("buddy-tunnel");
            if (!reaEnabled) {
                record("rea-android", ComponentStatus.NOT_READY, 0,
                        "REA channel is still active although disabled; a controlled Buddy tunnel restart is pending");
            } else if (ReaRuntimeInstaller.isReady(app)
                    && buddy != null && buddy.status == ComponentStatus.READY) {
                File buddyHealth = new File(app.getFilesDir(), "runtime/tunnel-client/health.url");
                if (RuntimeHealthProbe.isReaChannelReady(buddyHealth, 207)) {
                    record("rea-android", ComponentStatus.READY, 0,
                            "Pinned REA 207-tool/6-prompt local probe passed (REA 6.5.0); current REA stdio generation completed initialize, full tools/list and an accepted tools/call response");
                } else {
                    record("rea-android", ComponentStatus.AVAILABLE, 0,
                            "Pinned REA 207-tool/6-prompt local probe passed (REA 6.5.0); independent current-generation REA tools/call delivery proof is not yet complete or fresh");
                }
            } else {
                record("rea-android", ComponentStatus.NOT_READY, 0,
                        "REA channel is configured but its own live 207-tool/6-prompt proof or main tunnel readiness is not confirmed. " + ReaRuntimeInstaller.lastProbeFailureSummary());
            }
        } else if (!reaEnabled) {
            record("rea-android", ComponentStatus.STOPPED, 0, "Optional REA channel disabled by user");
        } else if (ReaRuntimeInstaller.isReady(app)) {
            record("rea-android", ComponentStatus.AVAILABLE, 0,
                    "Pinned REA runtime is ready but channel rea is not yet attached to the active Buddy profile");
        } else {
            record("rea-android", ComponentStatus.UNAVAILABLE, 0, "Pinned REA runtime is not currently verified. " + ReaRuntimeInstaller.lastProbeFailureSummary());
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
        if (!RuntimeProcessLauncher.processDirectoryExists(new File("/proc"), pid)) {
            record(id, ComponentStatus.STOPPED, 0,
                    "Recorded supervisor process has exited; automatic recovery may safely reconcile its stale marker");
            return;
        }
        if (readOwnedIdentity(runtimeDir, config) == null) {
            record(id, ComponentStatus.BLOCKED, pid, "PID or process identity could not be verified");
            return;
        }
        File health = new File(runtimeDir, "health.url");
        if (!RuntimeHealthProbe.isReady(health)) {
            record(id, ComponentStatus.RUNNING, pid, "Process identity confirmed; dynamic health endpoint not ready. " + profileDiagnostics(runtimeDir));
        } else if (!RuntimeHealthProbe.isMcpDiscovered(health, expectedTools)) {
            record(id, ComponentStatus.NOT_READY, pid, "Health ready; MCP discovery incomplete. " + profileDiagnostics(runtimeDir));
        } else if (!RuntimeHealthProbe.isRemoteConnected(health, expectedTools)) {
            record(id, ComponentStatus.NOT_READY, pid, "Health and MCP discovery passed; remote accepted delivery not confirmed. " + profileDiagnostics(runtimeDir));
        } else {
            record(id, ComponentStatus.READY, pid, SecretRedactor.redact(RuntimeHealthProbe.diagnostics(health)));
        }
    }

    private void monitorCycle() {
        if (closed) return;
        checkAllInternal();
        if (operationCancelled() || !autoRecovery) return;
        boolean anyDesired = isProfileDesired("buddy-tunnel") || isProfileDesired("rea-bridge") || isProfileDesired("droidmcp");
        if (!anyDesired) return;
        for (String id : Arrays.asList("buddy-tunnel", "rea-bridge", "droidmcp")) {
            if (operationCancelled()) return;
            if (!isProfileDesired(id)) continue;
            RuntimeSnapshot snapshot = store.snapshot(id);
            if ("droidmcp".equals(id) && !isBridgeLiveReady()) continue;
            if (snapshot == null || snapshot.status == ComponentStatus.READY
                    || snapshot.status == ComponentStatus.BLOCKED) continue;
            boolean missingProfile = snapshot.status == ComponentStatus.UNAVAILABLE
                    && "Profile is not installed".equals(snapshot.detail);
            if (snapshot.status == ComponentStatus.UNAVAILABLE && !missingProfile) continue;
            if (!Secrets.has(app, "tunnel_control_plane_api_key")) continue;
            int attempts = retryCounts.containsKey(id) ? retryCounts.get(id) : 0;
            String failure = snapshot.detail == null ? "" : snapshot.detail.toLowerCase(java.util.Locale.ROOT);
            RecoveryPolicy.ErrorClass error;
            if (missingProfile) {
                error = RecoveryPolicy.ErrorClass.PROCESS_MISSING;
            } else if (failure.contains("401") || failure.contains("403") || failure.contains("unauthorized")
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
            retryCounts.put(id, Math.min(attempts + 1, 10));
            retryAfter.put(id, now + decision.delayMillis);
            if ("rea-bridge".equals(id) || "droidmcp".equals(id)) {
                if (operationCancelled()) return;
                try {
                    ReaRuntimeInstaller.ensureHelperServers(app);
                } catch (Exception helperError) {
                    if (operationCancelled()) return;
                    record(id, ComponentStatus.ERROR, 0, "Helper payload recovery failed: " + safe(helperError));
                    breaker.recordFailure("helper-payload-recovery", now);
                    continue;
                }
            }
            startProfile(id, null);
        }

        if (operationCancelled()) return;
        // Reconcile an already-running main profile if the user's REA toggle or the
        // verified runtime state changed. The launcher stops only the exact owned PID.
        File buddyRuntimeDir = new File(app.getFilesDir(), "runtime/tunnel-client");
        File buddyConfig = new File(buddyRuntimeDir, "buddy-myai.yaml");
        boolean configuredRea = profileHasReaChannel(buddyConfig);
        if (isProfileDesired("buddy-tunnel") && buddyConfig.isFile()
                && configuredRea != reaChannelShouldBeAttached(configuredRea)
                && Secrets.has(app, "tunnel_control_plane_api_key")) {
            startProfile("buddy-tunnel", null);
        }

        // REA is an optional channel, not a fourth profile. Recover it independently,
        // then let startProfile perform a verified in-place identity-preserving restart.
        if (!operationCancelled() && isProfileDesired("buddy-tunnel")
                && app.getSharedPreferences("runtime", Context.MODE_PRIVATE).getBoolean("rea_enabled", true)
                && !LegacyRuntimeConflictDetector.hasLegacyReaConflict()
                && !ReaRuntimeInstaller.isReady(app)
                && Secrets.has(app, "tunnel_control_plane_api_key")) {
            int attempts = retryCounts.containsKey("rea-android") ? retryCounts.get("rea-android") : 0;
            long now = System.currentTimeMillis();
            long next = retryAfter.containsKey("rea-android") ? retryAfter.get("rea-android") : 0L;
            CircuitBreaker breaker = breakers.computeIfAbsent("rea-android",
                    key -> new CircuitBreaker(2, 120_000L));
            RecoveryPolicy.Decision decision = recovery.decide(RecoveryPolicy.ErrorClass.TRANSIENT, attempts);
            if (decision.retry && now >= next && breaker.mayProbe(now)) {
                retryCounts.put("rea-android", Math.min(attempts + 1, 10));
                retryAfter.put("rea-android", now + decision.delayMillis);
                try {
                    ReaRuntimeInstaller.ensureReady(app, null);
                    if (ReaRuntimeInstaller.isReady(app)) {
                        breaker.recordSuccess();
                        retryCounts.remove("rea-android");
                        retryAfter.remove("rea-android");
                        startProfile("buddy-tunnel", null);
                    }
                } catch (Exception error) {
                    if (operationCancelled()) return;
                    record("rea-android", ComponentStatus.ERROR, 0,
                            "Automatic REA recovery failed; Buddy main tunnel remains independent: " + safe(error));
                    breaker.recordFailure(error.getClass().getSimpleName(), now);
                }
            }
        }
    }

    private void requireBuddyMcp() throws Exception {
        if (operationCancelled()) throw new java.util.concurrent.CancellationException("Runtime operation cancelled");
        // The unified launch may be requested while Buddy's AccessibilityService was
        // dropped by Android. Reuse Buddy's existing guarded recovery path: it restores
        // access only when the user previously enabled it and the configured background
        // mode permits restoration. It never turns on a service the user switched off.
        if (BuddyService.get() == null) {
            BuddyService.restoreAccess(app);
        }
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            if (BuddyService.get() != null && RuntimeHealthProbe.isBuddyMcpAvailable(app)) return;
            Thread.sleep(250);
        }
        if (operationCancelled()) throw new java.util.concurrent.CancellationException("Runtime operation cancelled");
        throw new IllegalStateException("Buddy Accessibility/MCP host is not ready on 127.0.0.1:8766; enable Buddy Accessibility in Android Settings if automatic recovery was not permitted");
    }

    private void requireControlPlaneKey() {
        String key = Secrets.get(app, "tunnel_control_plane_api_key");
        if (key == null || key.trim().isEmpty()) throw new IllegalStateException("Control Plane API Key is missing");
    }

    private boolean isProfileDesired(String id) {
        SharedPreferences preferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String key = DESIRED_PROFILE_PREFIX + id;
        return preferences.contains(key) ? preferences.getBoolean(key, false) : desiredRunning;
    }

    private void setProfileDesired(String id, boolean desired) {
        if (!("buddy-tunnel".equals(id) || "rea-bridge".equals(id) || "droidmcp".equals(id))) return;
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(DESIRED_PROFILE_PREFIX + id, desired).apply();
        event(id, "DESIRED_PROFILE", desired ? "Profile selected for automatic recovery" : "Profile excluded from automatic recovery");
    }

    private void clearProfileDesiredOverrides() {
        SharedPreferences.Editor editor = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        editor.remove(DESIRED_PROFILE_PREFIX + "buddy-tunnel");
        editor.remove(DESIRED_PROFILE_PREFIX + "rea-bridge");
        editor.remove(DESIRED_PROFILE_PREFIX + "droidmcp");
        editor.apply();
    }

    private Set<String> selectedProfiles() {
        return new LinkedHashSet<>(Arrays.asList("rea-bridge", "droidmcp", "rea-android", "buddy-tunnel"));
    }

    private void record(String id, ComponentStatus status, int pid, String detail) {
        long now = System.currentTimeMillis();
        String safeDetail = SecretRedactor.redact(detail);
        RuntimeSnapshot previous = store.snapshot(id);
        int errors = previous == null ? 0 : previous.errorCount;
        boolean failed = status == ComponentStatus.ERROR || status == ComponentStatus.NOT_READY
                || status == ComponentStatus.BLOCKED || status == ComponentStatus.UNAVAILABLE;
        boolean detailChanged = previous == null
                || !(previous.detail == null ? "" : previous.detail).equals(safeDetail == null ? "" : safeDetail);
        if (failed && (previous == null || previous.status != status || detailChanged)) errors++;
        int retries = retryCounts.containsKey(id) ? retryCounts.get(id) : 0;
        store.saveSnapshot(new RuntimeSnapshot(id, status, now, pid, errors, retries, safeDetail));

        // Monitoring refreshes checkedAt every cycle, but the event log records state transitions,
        // not an identical heartbeat every 60 seconds. Changed failure evidence is still retained.
        boolean stateChanged = previous == null || previous.status != status || previous.pid != pid;
        if (stateChanged || (failed && detailChanged)) event(id, status.name(), safeDetail);
    }

    private void event(String id, String type, String message) {
        store.append(new DiagnosticEvent(System.currentTimeMillis(), id, type, SecretRedactor.redact(message)));
    }

    private void stage(Listener listener, String componentId, String message) {
        event(componentId, "START_STAGE", message);
        progress(listener, message);
    }

    private void recordBlockedIfNotReady(String id, String detail) {
        RuntimeSnapshot snapshot = store.snapshot(id);
        if (snapshot == null || snapshot.status != ComponentStatus.READY) {
            record(id, ComponentStatus.BLOCKED, snapshot == null ? 0 : snapshot.pid, detail);
        }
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
        boolean reaEnabled = app.getSharedPreferences("runtime", Context.MODE_PRIVATE)
                .getBoolean("rea_enabled", true);
        return areRequiredComponentsReady(
                store.snapshot("buddy-mcp"),
                store.snapshot("buddy-mcp-auth"),
                store.snapshot("buddy-tools"),
                store.snapshot("buddy-linux"),
                store.snapshot("rea-bridge"),
                store.snapshot("droidmcp"),
                store.snapshot("buddy-tunnel"),
                store.snapshot("rea-android"),
                reaEnabled);
    }

    static boolean areRequiredComponentsReady(RuntimeSnapshot buddyMcp,
                                               RuntimeSnapshot buddyMcpAuth,
                                               RuntimeSnapshot buddyTools,
                                               RuntimeSnapshot buddyLinux,
                                               RuntimeSnapshot bridge,
                                               RuntimeSnapshot droid,
                                               RuntimeSnapshot buddyTunnel,
                                               RuntimeSnapshot rea,
                                               boolean reaEnabled) {
        return isStatus(buddyMcp, ComponentStatus.READY)
                && isStatus(buddyMcpAuth, ComponentStatus.READY)
                && isStatus(buddyTools, ComponentStatus.READY)
                && (isStatus(buddyLinux, ComponentStatus.AVAILABLE)
                    || isStatus(buddyLinux, ComponentStatus.READY))
                && isStatus(bridge, ComponentStatus.READY)
                && isStatus(droid, ComponentStatus.READY)
                && isStatus(buddyTunnel, ComponentStatus.READY)
                && isStatus(rea, reaEnabled ? ComponentStatus.READY : ComponentStatus.STOPPED);
    }

    private static boolean isStatus(RuntimeSnapshot snapshot, ComponentStatus expected) {
        return snapshot != null && snapshot.status == expected;
    }

    static boolean shouldDowngradeDroidReadiness(RuntimeSnapshot droid, RuntimeSnapshot bridge) {
        return droid != null && droid.status == ComponentStatus.READY
                && (bridge == null || bridge.status != ComponentStatus.READY);
    }

    private void submit(Listener listener, Work work) {
        submitInternal(listener, work, false, false, "operation", false);
    }

    private void submitStart(Listener listener, Work work) {
        submitInternal(listener, work, false, false, "start", true);
    }

    private void submitMonitor(Listener listener, Work work) {
        submitInternal(listener, work, false, false, "monitor", false);
    }

    private void submitStop(Listener listener, boolean terminalStop, Work work) {
        submitInternal(listener, work, true, terminalStop, "stop", false);
    }

    private void submitInternal(Listener listener, Work work, boolean stopOperation,
                                boolean terminalStop, String operationKind, boolean priorityStart) {
        if (closed) {
            if (listener != null) listener.onFinished(false);
            return;
        }
        boolean queuedStart = false;
        boolean admitted;
        if (stopOperation) {
            admitted = operationGate.tryQueueStop(terminalStop);
        } else if (priorityStart) {
            InFlightGate.StartAdmission startAdmission = operationGate.tryAcquireStart();
            admitted = startAdmission != InFlightGate.StartAdmission.REJECTED;
            queuedStart = startAdmission == InFlightGate.StartAdmission.QUEUED_BEHIND_MONITOR;
        } else {
            admitted = operationGate.tryAcquire(operationKind);
        }
        if (!admitted) {
            event("system", "OPERATION_REJECTED",
                    stopOperation ? "A stop/restart is already pending"
                            : "Another lifecycle operation is already running");
            if (listener != null) listener.onFinished(false);
            return;
        }
        // Only accepted preempting operations advance the epoch.
        if (stopOperation || queuedStart) cancellationEpoch.incrementAndGet();
        final long operationEpoch = cancellationEpoch.get();
        if (stopOperation || queuedStart) {
            Thread running = activeWorkerThread;
            boolean interruptRunning = stopOperation ? activeWorkerKind != null
                    : "monitor".equals(activeWorkerKind);
            if (interruptRunning && running != null && running != Thread.currentThread()) running.interrupt();
        }
        final boolean startWasQueued = queuedStart;
        try {
            worker.execute(() -> {
                if (!closed) Thread.interrupted(); // clear an interrupt left by the preceding, cancelled task
                if (stopOperation) operationGate.markStopStarted(terminalStop);
                else if (startWasQueued) operationGate.markStartStarted();
                activeOperationEpoch = operationEpoch;
                activeWorkerThread = Thread.currentThread();
                activeWorkerKind = operationKind;
                boolean result = false;
                try {
                    if (!operationCancelled()) result = work.run();
                    if (operationCancelled()) result = false;
                } catch (Exception error) {
                    if (!operationCancelled()) {
                        event("system", "ERROR", safe(error));
                        progress(listener, safe(error));
                    } else {
                        event("system", "OPERATION_CANCELLED", "Lifecycle operation cancelled by a newer stop/start request");
                    }
                } finally {
                    if (operationCancelled()) result = false;
                    activeWorkerThread = null;
                    activeWorkerKind = null;
                    if (stopOperation) operationGate.releaseStop(terminalStop);
                    else operationGate.release();
                    if (listener != null) listener.onFinished(result);
                }
            });
        } catch (RejectedExecutionException rejected) {
            if (stopOperation) operationGate.cancelQueuedStop(terminalStop);
            else if (startWasQueued) operationGate.cancelQueuedStart();
            else operationGate.release();
            event("system", "OPERATION_REJECTED", "Lifecycle worker is shutting down; operation was not queued");
            if (listener != null) listener.onFinished(false);
        }
    }

    private boolean operationCancelled() {
        return closed || Thread.currentThread().isInterrupted()
                || activeOperationEpoch != cancellationEpoch.get();
    }

    private boolean isBridgeLiveReady() {
        File runtimeDir = new File(app.getFilesDir(), "runtime/bridge-tunnel");
        File config = new File(runtimeDir, "stdio-mcp.yaml");
        File health = new File(runtimeDir, "health.url");
        RuntimeSnapshot bridge = store.snapshot("rea-bridge");
        boolean identityVerified = readOwnedIdentity(runtimeDir, config) != null;
        boolean healthReady = RuntimeHealthProbe.isReady(health);
        boolean mcpDiscovered = RuntimeHealthProbe.isMcpDiscovered(health, 6);
        boolean remoteAccepted = RuntimeHealthProbe.isRemoteConnected(health, 6);
        return isDroidMcpLaunchAllowed(bridge, identityVerified, healthReady, mcpDiscovered, remoteAccepted);
    }

    static boolean isDroidMcpLaunchAllowed(RuntimeSnapshot bridge, boolean identityVerified,
                                           boolean healthReady, boolean mcpDiscovered,
                                           boolean remoteAccepted) {
        return bridge != null && bridge.status == ComponentStatus.READY
                && identityVerified && healthReady && mcpDiscovered && remoteAccepted;
    }

    private final class ProductionStartupHooks implements StartupHooks {
        @Override public void requireBuddyMcp() throws Exception {
            JitiRuntimeController.this.requireBuddyMcp();
        }
        @Override public void requireControlPlaneKey() {
            JitiRuntimeController.this.requireControlPlaneKey();
        }
        @Override public void installLinux() throws Exception {
            Linux.install(app);
        }
        @Override public boolean isReaEnabled() {
            return app.getSharedPreferences("runtime", Context.MODE_PRIVATE)
                    .getBoolean("rea_enabled", true);
        }
        @Override public boolean hasLegacyReaConflict() {
            return LegacyRuntimeConflictDetector.hasLegacyReaConflict();
        }
        @Override public void ensureReaReady(StartupProgress progress) throws Exception {
            ReaRuntimeInstaller.ensureReady(app, progress::onProgress);
        }
        @Override public boolean isReaReady() {
            return ReaRuntimeInstaller.isReady(app);
        }
        @Override public void ensureHelperNodeRuntime() throws Exception {
            ReaRuntimeInstaller.ensureHelperNodeRuntime(app);
        }
        @Override public void ensureHelperServers() throws Exception {
            ReaRuntimeInstaller.ensureHelperServers(app);
        }
        @Override public boolean startProfile(String id, Listener listener) {
            return JitiRuntimeController.this.startProfile(id, listener);
        }
        @Override public void checkAllInternal() {
            JitiRuntimeController.this.checkAllInternal();
        }
    }

    private interface Work { boolean run() throws Exception; }

    void shutdown() {
        if (closed) return;
        closed = true;
        cancellationEpoch.incrementAndGet();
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
