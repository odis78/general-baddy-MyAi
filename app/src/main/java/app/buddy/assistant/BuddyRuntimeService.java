package app.buddy.assistant;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** User-visible foreground owner for the ChatGPT-to-Buddy Tunnel Client process. */
public final class BuddyRuntimeService extends Service {
    static final String ACTION_START = "app.buddy.assistant.runtime.START";
    static final String ACTION_STOP = "app.buddy.assistant.runtime.STOP";
    private static final String TAG = "BuddyRuntime";
    private static final String CHANNEL = "buddy_runtime";
    private static final int NOTIFICATION_ID = 7316;

    private ScheduledExecutorService executor;
    private ScheduledExecutorService helperExecutor;
    private RuntimeSupervisor supervisor;
    private RuntimeSupervisor bridgeSupervisor;
    private RuntimeSupervisor droidMcpSupervisor;
    private RuntimeRecoveryPolicy recovery;
    private ScheduledFuture<?> monitorTask;
    private ScheduledFuture<?> retryTask;
    private ScheduledFuture<?> reaMonitorTask;
    private ScheduledFuture<?> reaRetryTask;
    private RuntimeRecoveryPolicy reaRecovery;
    private RuntimeRecoveryPolicy bridgeRecovery;
    private RuntimeRecoveryPolicy droidMcpRecovery;
    private RuntimeRecoveryPolicy helperOrchestrationRecovery;
    private volatile boolean stopping;
    private final RuntimeLifecycleGate helperLifecycle = new RuntimeLifecycleGate();
    private boolean retryScheduled;
    private boolean mainAttemptRunning;
    private boolean reaRetryScheduled;
    private boolean reaAttemptRunning;
    private boolean reaProfileReconcileScheduled;
    private volatile boolean reaChannelConfigured;
    private volatile boolean mainRemoteVerified;
    private volatile boolean bridgeRemoteVerified;
    private volatile boolean droidRemoteVerified;

    static void start(Context context) {
        Intent intent = new Intent(context, BuddyRuntimeService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
        else context.startService(intent);
    }

    static void stop(Context context) {
        Intent intent = new Intent(context, BuddyRuntimeService.class).setAction(ACTION_STOP);
        context.startService(intent);
    }

    @Override public void onCreate() {
        super.onCreate();
        createChannel();
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "buddy-runtime-supervisor");
            thread.setDaemon(true);
            return thread;
        });
        Context app = getApplicationContext();
        supervisor = new RuntimeSupervisor(app);
        bridgeSupervisor = new RuntimeSupervisor(app, new java.io.File(app.getFilesDir(), "runtime/bridge-tunnel"),
                () -> RuntimeProcessLauncher.startBridgeConfigured(app), false);
        droidMcpSupervisor = new RuntimeSupervisor(app, new java.io.File(app.getFilesDir(), "runtime/droidmcp-tunnel"),
                () -> RuntimeProcessLauncher.startDroidMcpConfigured(app), false);
        helperExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "buddy-rea-supervisor");
            thread.setDaemon(true);
            return thread;
        });
        recovery = new RuntimeRecoveryPolicy(1000, 60000);
        reaRecovery = new RuntimeRecoveryPolicy(5000, 120000);
        bridgeRecovery = new RuntimeRecoveryPolicy(5000, 120000);
        droidMcpRecovery = new RuntimeRecoveryPolicy(5000, 120000);
        helperOrchestrationRecovery = new RuntimeRecoveryPolicy(5000, 120000);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            requestStop();
            return START_NOT_STICKY;
        }
        // A stop request owns this Service instance until its supervisors are torn
        // down. Never revive a shut-down helperExecutor in the same instance.
        if (stopping) {
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        promoteToForeground(getString(R.string.runtime_notification_starting));
        if (recovery != null && recovery.isExhausted()) recovery.reset();
        if (reaRecovery != null && reaRecovery.isExhausted()) reaRecovery.reset();
        if (bridgeRecovery != null && bridgeRecovery.isExhausted()) bridgeRecovery.reset();
        if (droidMcpRecovery != null && droidMcpRecovery.isExhausted()) droidMcpRecovery.reset();
        if (helperOrchestrationRecovery != null && helperOrchestrationRecovery.isExhausted()) helperOrchestrationRecovery.reset();
        scheduleAttempt(0);
        return START_STICKY;
    }

    private synchronized void scheduleAttempt(long delayMs) {
        if (executor == null || stopping || retryScheduled || mainAttemptRunning) return;
        if (recovery != null && !recovery.canRetry()) {
            setPersistentState("RETRY_LIMIT_REACHED", "Main tunnel recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
            return;
        }
        enqueueMainAttempt(delayMs);
    }

    private synchronized void enqueueMainAttempt(long delayMs) {
        if (executor == null || stopping || retryScheduled) return;
        retryScheduled = true;
        retryTask = executor.schedule(() -> {
            synchronized (BuddyRuntimeService.this) {
                retryScheduled = false;
                mainAttemptRunning = true;
            }
            try {
                attemptStart();
            } finally {
                synchronized (BuddyRuntimeService.this) { mainAttemptRunning = false; }
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    /**
     * Consume one retry budget entry only when no main retry is already queued.
     * The monitor can observe the same degraded state many times before a delayed
     * retry runs; it must not exhaust the budget for a single pending retry.
     */
    private synchronized void scheduleMainRetry(boolean fromActiveAttempt) {
        if (executor == null || stopping || retryScheduled || recovery == null
                || (mainAttemptRunning && !fromActiveAttempt)) return;
        if (!recovery.canRetry()) {
            setPersistentState("RETRY_LIMIT_REACHED",
                    "Main tunnel recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
            return;
        }
        long delay = recovery.nextDelayMillis();
        updateNotification(getString(R.string.runtime_notification_retry,
                Math.max(1, TimeUnit.MILLISECONDS.toSeconds(delay))));
        // This retry already consumed its budget entry. Enqueue directly so the
        // eighth and final permitted attempt is not rejected by scheduleAttempt().
        enqueueMainAttempt(delay);
    }

    /**
     * All main tunnel profile mutations are serialized on the main supervisor
     * executor. Stop the old process before publishing a different REA profile.
     */
    private synchronized void scheduleReaProfileReconcile() {
        if (executor == null || stopping || reaProfileReconcileScheduled) return;
        reaProfileReconcileScheduled = true;
        executor.execute(() -> {
            try {
                if (stopping || supervisor == null) return;
                if (supervisor.isProcessAlive()) supervisor.stop();
                reaChannelConfigured = false;
                mainRemoteVerified = false;
                scheduleAttempt(0);
            } finally {
                synchronized (BuddyRuntimeService.this) {
                    reaProfileReconcileScheduled = false;
                }
            }
        });
    }

    private void attemptStart() {
        if (stopping || supervisor == null) return;
        try {
            android.content.SharedPreferences prefs = getSharedPreferences("runtime", MODE_PRIVATE);
            // Start helper recovery before main-route checks so Bridge/Droid can recover if the main tunnel is offline.
            scheduleReaAttempt(0);
            boolean reaPreference = prefs.getBoolean("rea_enabled", true);
            boolean legacyReaConflict = hasLegacyReaConflict();
            // The base Buddy tunnel starts independently; REA is an optional channel.
            // The old Termux main tunnel owns health port 39073; Test220/Test223/Test224 have separate MCP ports.
            // Never duplicate the existing main tunnel identity or mistake this build's own listener for a conflict.
            if (hasLegacyMainConflict()) {
                setPersistentState("EXTERNAL_CONFLICT",
                        "Another Buddy MCP endpoint is already listening; no duplicate main tunnel was started.");
                updateNotification(getString(R.string.runtime_notification_external_conflict));
                enqueueMainAttempt(TimeUnit.SECONDS.toMillis(30));
                return;
            }
            boolean reaReadyForChannel = ReaRuntimeInstaller.isReady(this);
            boolean desiredReaChannel = RuntimeStartupPolicy.shouldEnableReaChannel(reaPreference, reaReadyForChannel, legacyReaConflict);
            if (RuntimeStartupPolicy.shouldRestartForReaChannelChange(
                    supervisor.isProcessAlive(), desiredReaChannel, reaChannelConfigured)) supervisor.stop();
            if (!supervisor.isReady()) mainRemoteVerified = false;
            boolean ready = supervisor.start();
            // Record the profile actually launched before waiting for remote delivery; otherwise retries restart it forever.
            if (supervisor.isProcessAlive()) reaChannelConfigured = desiredReaChannel;
            int expectedMainTools = reaChannelConfigured ? 207 : 0;
            if (ready && !supervisor.isMcpDiscovered(expectedMainTools)) {
                mainRemoteVerified = false;
                setPersistentState("DEGRADED", supervisor.diagnosticsSummary() + " · MCP initialize/tools/list not yet complete");
                scheduleMainRetry(true);
                return;
            }
            if (ready && !mainRemoteVerified && !supervisor.isRemoteConnected(expectedMainTools)) {
                setPersistentState("CONTROL_PLANE_WAITING",
                        supervisor.diagnosticsSummary() + " · waiting for the first accepted remote response");
                scheduleMainRetry(true);
                return;
            }
            if (ready && !mainRemoteVerified) mainRemoteVerified = true;
            if (ready && !supervisor.isControlPlanePolling(expectedMainTools)) {
                mainRemoteVerified = false;
                setPersistentState("CONTROL_PLANE_WAITING",
                        supervisor.diagnosticsSummary() + " · prior remote response verified; control-plane polling is not fresh");
                scheduleMainRetry(true);
                return;
            }
            if (ready) {
                recovery.reset();
                setPersistentState("READY", supervisor.diagnosticsSummary() + " · reconnects=" + recovery.failures());
                if (reaChannelConfigured) {
                    setReaPersistentState("CHANNEL_CONFIGURED",
                            "REA 6.5.0 is a second MCP channel under Buddy's existing tunnel; current CLI Doctor 207/207 tools and 6/6 prompts · " + supervisor.diagnosticsSummary());
                    updateNotification(getString(R.string.runtime_notification_ready_with_rea));
                    scheduleReaAttempt(0);
                } else if (!prefs.getBoolean("rea_enabled", true)) {
                    setReaPersistentState("DISABLED", "REA channel disabled; no separate REA tunnel is created.");
                    updateNotification(getString(R.string.runtime_notification_ready));
                } else {
                    setReaPersistentState("INSTALL_REQUIRED",
                            "Installing REA, Bridge and read-only DroidMCP inside Buddy's Alpine/PRoot runtime.");
                    updateNotification(getString(R.string.runtime_notification_rea_installing, "Preparing internal MCP servers"));
                    scheduleReaAttempt(0);
                }
                startMonitor();
            } else {
                String lastError = supervisor.lastError();
                if (lastError.contains("occupied by a different Buddy build")) {
                    setPersistentState("EXTERNAL_CONFLICT", lastError);
                    updateNotification(getString(R.string.runtime_notification_external_conflict));
                    enqueueMainAttempt(TimeUnit.SECONDS.toMillis(30));
                } else {
                    setPersistentState("WAITING", supervisor.diagnosticsSummary()
                            + " · reconnectAttempt=" + (recovery.failures() + 1) + " · lastError=" + lastError);
                    scheduleMainRetry(true);
                }
            }
        } catch (IllegalStateException e) {
            String message = safeMessage(e);
            setPersistentState("NEEDS_SETUP", message);
            updateNotification(getString(R.string.runtime_notification_setup));
            Log.w(TAG, "Runtime setup required: " + message);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        } catch (Exception e) {
            if (stopping) return;
            String message = safeMessage(e);
            setPersistentState("ERROR", supervisor.diagnosticsSummary() + " · reconnectAttempt=" + recovery.failures() + " · lastError=" + message);
            Log.w(TAG, "Tunnel Client start failed: " + message);
            scheduleMainRetry(true);
        }
    }

    private synchronized void scheduleReaAttempt(long delayMs) {
        if (helperExecutor == null || stopping || reaRetryScheduled || reaAttemptRunning) return;
        // An immediate pass reconciles profile changes and records external conflicts.
        // Delayed monitor passes must respect each component's independent retry budget.
        if (delayMs > 0 && !canRetryAnyHelper()) return;
        enqueueReaAttempt(delayMs);
    }

    /** Queue a retry whose component/orchestration budget has already been consumed. */
    private synchronized void enqueueReaAttempt(long delayMs) {
        if (helperExecutor == null || stopping || reaRetryScheduled) return;
        reaRetryScheduled = true;
        reaRetryTask = helperExecutor.schedule(() -> {
            synchronized (BuddyRuntimeService.this) {
                reaRetryScheduled = false;
                reaAttemptRunning = true;
            }
            try {
                attemptReaStart();
            } finally {
                synchronized (BuddyRuntimeService.this) { reaAttemptRunning = false; }
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private boolean canRetryAnyHelper() {
        if (stopping || reaRecovery == null || bridgeRecovery == null || droidMcpRecovery == null
                || helperOrchestrationRecovery == null) return false;
        android.content.SharedPreferences prefs = getSharedPreferences("runtime", MODE_PRIVATE);
        boolean reaNeeded = prefs.getBoolean("rea_enabled", true) && !hasLegacyReaConflict()
                && reaRecovery.canRetry();
        boolean bridgeNeeded = !hasLegacyBridgeConflict() && bridgeRecovery.canRetry();
        boolean droidNeeded = !hasLegacyDroidMcpConflict() && droidMcpRecovery.canRetry();
        boolean orchestrationRetryNeeded = helperOrchestrationRecovery.failures() > 0
                && helperOrchestrationRecovery.canRetry();
        return reaNeeded || bridgeNeeded || droidNeeded || orchestrationRetryNeeded;
    }

    private void attemptReaStart() {
        if (stopping || supervisor == null || helperExecutor == null) return;
        android.content.SharedPreferences prefs = getSharedPreferences("runtime", MODE_PRIVATE);
        boolean reaPreference = prefs.getBoolean("rea_enabled", true);
        boolean legacyReaConflict = hasLegacyReaConflict();
        boolean reaRuntimeReady = !reaPreference;
        try {
            // Install each helper payload in its own transaction so one failure cannot block the other.
            boolean bridgePayloadReady = bridgeRecovery.canRetry();
            if (bridgePayloadReady) try {
                ReaRuntimeInstaller.ensureBridgeServer(getApplicationContext());
            } catch (Exception bridgePayloadError) {
                bridgePayloadReady = false;
                setBridgePersistentState("ERROR", "Bridge payload repair failed: " + safeMessage(bridgePayloadError));
            }
            boolean droidPayloadReady = droidMcpRecovery.canRetry();
            if (droidPayloadReady) try {
                ReaRuntimeInstaller.ensureDroidMcpServer(getApplicationContext());
            } catch (Exception droidPayloadError) {
                droidPayloadReady = false;
                setDroidPersistentState("ERROR", "DroidMCP payload repair failed: " + safeMessage(droidPayloadError));
            }
            if (stopping || Thread.currentThread().isInterrupted()) return;
            boolean droidReady;
            if (hasLegacyDroidMcpConflict()) {
                if (droidMcpSupervisor.isProcessAlive()) droidMcpSupervisor.stop();
                droidRemoteVerified = false;
                droidMcpRecovery.reset();
                setDroidPersistentState("EXTERNAL_CONFLICT",
                        "A legacy Termux DroidMCP port is occupied; Buddy stopped only its own duplicate helper.");
                droidReady = false;
            } else if (!droidMcpRecovery.canRetry()) {
                setDroidPersistentState("RETRY_LIMIT_REACHED",
                        "DroidMCP recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
                droidReady = false;
            } else if (!droidPayloadReady) {
                if (droidMcpSupervisor.isProcessAlive()) droidMcpSupervisor.stop();
                droidRemoteVerified = false;
                droidReady = false;
            } else {
                try {
                    if (!droidMcpSupervisor.isReady()) droidRemoteVerified = false;
                    droidReady = RuntimeHelperBootstrap.startOne(helperLifecycle,
                            () -> droidMcpSupervisor.start(),
                            (state, detail) -> setDroidPersistentState(state, "READY".equals(state) ? detail + " · " + droidMcpSupervisor.diagnosticsSummary() : detail),
                            "read-only filesystem tools; internal DroidMCP 0.4.0",
                            () -> droidMcpSupervisor.lastError());
                    if (droidReady && !droidMcpSupervisor.isMcpDiscovered(5)) {
                        setDroidPersistentState("DEGRADED", droidMcpSupervisor.diagnosticsSummary() + " · 5-tool catalog not yet complete");
                        droidReady = false;
                    } else if (droidReady && !droidRemoteVerified) {
                        if (droidMcpSupervisor.isRemoteConnected(5)) droidRemoteVerified = true;
                        else {
                            setDroidPersistentState("DEGRADED", droidMcpSupervisor.diagnosticsSummary() + " · waiting for the first accepted remote response");
                            droidReady = false;
                        }
                    }
                    if (droidReady && droidRemoteVerified && !droidMcpSupervisor.isControlPlanePolling(5)) {
                        setDroidPersistentState("DEGRADED", droidMcpSupervisor.diagnosticsSummary() + " · control-plane polling is not fresh");
                        droidReady = false;
                    }
                } catch (Exception droidError) {
                    droidRemoteVerified = false;
                    droidReady = false;
                    setDroidPersistentState("ERROR", "DroidMCP startup failed: " + safeMessage(droidError));
                }
            }
            boolean sourceReady = bridgePayloadReady && !hasLegacyBridgeConflict();
            if (sourceReady) {
                try {
                    ReaRuntimeInstaller.ensureSourceCheckout(getApplicationContext());
                } catch (Exception sourceError) {
                    sourceReady = false;
                    setBridgePersistentState("SOURCE_ERROR",
                            "Pinned REA source checkout could not be verified/recovered: " + safeMessage(sourceError));
                }
            }
            boolean bridgeReady;
            if (hasLegacyBridgeConflict()) {
                if (bridgeSupervisor.isProcessAlive()) bridgeSupervisor.stop();
                bridgeRemoteVerified = false;
                bridgeRecovery.reset();
                setBridgePersistentState("EXTERNAL_CONFLICT",
                        "Legacy Bridge health port 18080 is occupied; Buddy stopped only its own duplicate helper.");
                bridgeReady = false;
            } else if (!bridgeRecovery.canRetry()) {
                setBridgePersistentState("RETRY_LIMIT_REACHED",
                        "Bridge recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
                bridgeReady = false;
            } else if (!sourceReady) {
                if (bridgeSupervisor.isProcessAlive()) bridgeSupervisor.stop();
                bridgeRemoteVerified = false;
                bridgeReady = false;
            } else {
                try {
                    if (!bridgeSupervisor.isReady()) bridgeRemoteVerified = false;
                    bridgeReady = RuntimeHelperBootstrap.startOne(helperLifecycle,
                            () -> bridgeSupervisor.start(),
                            (state, detail) -> setBridgePersistentState(state, "READY".equals(state) ? detail + " · " + bridgeSupervisor.diagnosticsSummary() : detail),
                            "6 tools; internal Bridge 0.1.3",
                            () -> bridgeSupervisor.lastError());
                    if (bridgeReady && !bridgeSupervisor.isMcpDiscovered(6)) {
                        setBridgePersistentState("DEGRADED", bridgeSupervisor.diagnosticsSummary() + " · 6-tool catalog not yet complete");
                        bridgeReady = false;
                    } else if (bridgeReady && !bridgeRemoteVerified) {
                        if (bridgeSupervisor.isRemoteConnected(6)) bridgeRemoteVerified = true;
                        else {
                            setBridgePersistentState("DEGRADED", bridgeSupervisor.diagnosticsSummary() + " · waiting for the first accepted remote response");
                            bridgeReady = false;
                        }
                    }
                    if (bridgeReady && bridgeRemoteVerified && !bridgeSupervisor.isControlPlanePolling(6)) {
                        setBridgePersistentState("DEGRADED", bridgeSupervisor.diagnosticsSummary() + " · control-plane polling is not fresh");
                        bridgeReady = false;
                    }
                } catch (Exception bridgeError) {
                    bridgeRemoteVerified = false;
                    bridgeReady = false;
                    setBridgePersistentState("ERROR", "Bridge startup failed: " + safeMessage(bridgeError));
                }
            }
            if (reaPreference && !legacyReaConflict && reaRecovery.canRetry()) {
                try {
                    ReaRuntimeInstaller.ensureReady(getApplicationContext(), message -> {
                        if (!stopping) updateNotification(getString(R.string.runtime_notification_rea_installing, message));
                    });
                    reaRuntimeReady = ReaRuntimeInstaller.isReady(this);
                    if (!reaRuntimeReady) throw new IllegalStateException("REA runtime did not pass its live verification");
                } catch (Exception reaError) {
                    reaRuntimeReady = false;
                    setReaPersistentState("DEGRADED", "REA 6.5.0 recovery failed; base Buddy tunnel and independent helpers will continue: " + safeMessage(reaError));
                }
            } else if (reaPreference && !legacyReaConflict && !reaRecovery.canRetry()) {
                reaRuntimeReady = ReaRuntimeInstaller.isVerified(this);
                setReaPersistentState("RETRY_LIMIT_REACHED",
                        "REA recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
            } else if (legacyReaConflict) {
                setReaPersistentState("EXTERNAL_CONFLICT",
                        "Legacy REA-Termux-Android is active; only the internal REA channel is withheld.");
            } else {
                setReaPersistentState("DISABLED", "REA channel disabled by preference.");
            }
            if (stopping || Thread.currentThread().isInterrupted()) return;
            boolean desiredReaChannel = RuntimeStartupPolicy.shouldEnableReaChannel(
                    reaPreference, reaRuntimeReady, legacyReaConflict);
            boolean reaProfileMismatch = reaChannelConfigured != desiredReaChannel;
            if (reaProfileMismatch && !hasLegacyMainConflict()) {
                // Profile state is owned by the main executor. Never publish "not configured"
                // while a live process may still be running the previous profile.
                scheduleReaProfileReconcile();
            }
            if (stopping || Thread.currentThread().isInterrupted()) return;
            helperOrchestrationRecovery.reset();
            long nextHelperDelay = Long.MAX_VALUE;
            if (bridgeReady || hasLegacyBridgeConflict()) bridgeRecovery.reset();
            else {
                if (bridgeRecovery.canRetry()) nextHelperDelay = Math.min(nextHelperDelay, bridgeRecovery.nextDelayMillis());
                if (!bridgeRecovery.canRetry()) setBridgePersistentState("RETRY_LIMIT_REACHED",
                        "Bridge recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
            }
            if (droidReady || hasLegacyDroidMcpConflict()) droidMcpRecovery.reset();
            else {
                if (droidMcpRecovery.canRetry()) nextHelperDelay = Math.min(nextHelperDelay, droidMcpRecovery.nextDelayMillis());
                if (!droidMcpRecovery.canRetry()) setDroidPersistentState("RETRY_LIMIT_REACHED",
                        "DroidMCP recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
            }
            if (!reaPreference || legacyReaConflict || reaRuntimeReady) reaRecovery.reset();
            else {
                if (reaRecovery.canRetry()) nextHelperDelay = Math.min(nextHelperDelay, reaRecovery.nextDelayMillis());
                if (!reaRecovery.canRetry()) setReaPersistentState("RETRY_LIMIT_REACHED",
                        "REA recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
            }

            if (bridgeReady && droidReady) {
                if (legacyReaConflict) {
                    setReaPersistentState("EXTERNAL_CONFLICT",
                            "Legacy REA-Termux-Android is still active on port 41145; internal rea channel is withheld to prevent duplicate tools. Bridge and DroidMCP remain independent.");
                } else if (!reaPreference) {
                    setReaPersistentState("DISABLED",
                            "REA channel disabled by preference; Bridge and DroidMCP remain independent.");
                } else if (!reaRuntimeReady) {
                    setReaPersistentState(reaRecovery.canRetry() ? "DEGRADED" : "RETRY_LIMIT_REACHED",
                            reaRecovery.canRetry()
                                    ? "REA 6.5.0 is not live-verified; Bridge and DroidMCP are ready and REA recovery continues."
                                    : "REA recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
                } else if (reaChannelConfigured) {
                    setReaPersistentState("CHANNEL_CONFIGURED",
                            "REA 6.5.0 is configured as the main tunnel's rea channel; live tools/list 207/207 and 6/6 prompts · " + supervisor.diagnosticsSummary());
                } else {
                    setReaPersistentState("INSTALL_READY",
                            "REA 6.5.0 is verified; the main tunnel will add its rea channel when available.");
                }
                updateNotification(getString(
                        reaPreference && !legacyReaConflict && reaChannelConfigured
                                ? R.string.runtime_notification_ready_with_rea
                                : R.string.runtime_notification_ready));
            } else if (nextHelperDelay != Long.MAX_VALUE) {
                updateNotification(getString(R.string.runtime_notification_rea_retry,
                        Math.max(1, TimeUnit.MILLISECONDS.toSeconds(nextHelperDelay))));
                enqueueReaAttempt(nextHelperDelay);
            }
            // Keep watching even when a helper is blocked by a legacy port or has exhausted retries.
            // This lets the service notice when the conflict clears or a manual cycle resets budgets.
            startReaMonitor();
        } catch (Exception e) {
            if (stopping) return;
            String message = safeMessage(e);
            if (reaChannelConfigured) {
                setReaPersistentState("CHANNEL_CONFIGURED",
                        "REA 6.5.0 remains configured in the main tunnel; helper orchestration recovery is pending: " + message);
            } else {
                setReaPersistentState("BOOTSTRAP_INTERRUPTED", message);
            }
            Log.w(TAG, "Buddy-local helper bootstrap interrupted: " + message);
            if (helperOrchestrationRecovery.canRetry()) {
                long delay = helperOrchestrationRecovery.nextDelayMillis();
                updateNotification(getString(R.string.runtime_notification_rea_retry,
                        Math.max(1, TimeUnit.MILLISECONDS.toSeconds(delay))));
                enqueueReaAttempt(delay);
            } else if (!reaChannelConfigured) {
                setReaPersistentState("RETRY_LIMIT_REACHED",
                        "Helper orchestration recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
            }
        }
    }

    private void startReaMonitor() {
        if (reaMonitorTask != null && !reaMonitorTask.isDone()) return;
        if (helperExecutor == null) return;
        reaMonitorTask = helperExecutor.scheduleWithFixedDelay(() -> {
            if (stopping) return;
            int expectedMainTools = reaChannelConfigured ? 207 : 0;
            boolean mainReady = supervisor != null && supervisor.isReady()
                    && supervisor.isMcpDiscovered(expectedMainTools) && mainRemoteVerified
                    && supervisor.isControlPlanePolling(expectedMainTools);
            boolean legacyMainConflict = hasLegacyMainConflict();
            boolean bridgeConflict = hasLegacyBridgeConflict();
            boolean droidConflict = hasLegacyDroidMcpConflict();
            boolean legacyReaConflict = hasLegacyReaConflict();
            boolean reaPreference = getSharedPreferences("runtime", MODE_PRIVATE)
                    .getBoolean("rea_enabled", true);
            boolean reaRuntimeReady = ReaRuntimeInstaller.isVerified(this);
            boolean desiredReaChannel = reaPreference && !legacyReaConflict && reaRuntimeReady;
            boolean reaProfileMismatch = reaChannelConfigured != desiredReaChannel;
            boolean reaNeedsBootstrap = reaPreference && !reaRuntimeReady;

            if (bridgeConflict && bridgeSupervisor != null && bridgeSupervisor.isProcessAlive()) {
                bridgeSupervisor.stop();
                bridgeRemoteVerified = false;
            }
            if (droidConflict && droidMcpSupervisor != null && droidMcpSupervisor.isProcessAlive()) {
                droidMcpSupervisor.stop();
                droidRemoteVerified = false;
            }

            boolean bridgeReady = !bridgeConflict && bridgeSupervisor != null
                    && bridgeSupervisor.isReady() && bridgeSupervisor.isMcpDiscovered(6)
                    && bridgeRemoteVerified && bridgeSupervisor.isControlPlanePolling(6);
            boolean droidReady = !droidConflict && droidMcpSupervisor != null
                    && droidMcpSupervisor.isReady() && droidMcpSupervisor.isMcpDiscovered(5)
                    && droidRemoteVerified && droidMcpSupervisor.isControlPlanePolling(5);

            if (legacyReaConflict) {
                setReaPersistentState("EXTERNAL_CONFLICT",
                        "Legacy REA-Termux-Android is active on port 41145; internal rea channel is withheld to prevent duplicate tools.");
            } else if (!reaPreference) {
                setReaPersistentState("DISABLED",
                        "REA 6.5.0 is installed; its main-tunnel channel is disabled by preference.");
            } else if (!reaRuntimeReady) {
                setReaPersistentState(reaRecovery.canRetry() ? "DEGRADED" : "RETRY_LIMIT_REACHED",
                        reaRecovery.canRetry()
                                ? "REA 6.5.0 is not currently live-verified; internal recovery is continuing."
                                : "REA recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
            } else if (reaChannelConfigured) {
                setReaPersistentState("CHANNEL_CONFIGURED",
                        "REA 6.5.0 is configured in the main Buddy tunnel; expected public catalog 207 tools / 6 prompts.");
            } else {
                setReaPersistentState("INSTALL_READY",
                        "REA 6.5.0 is verified; the main tunnel profile still needs its rea channel enabled.");
            }

            if (mainReady && bridgeReady && droidReady
                    && !reaProfileMismatch && !reaNeedsBootstrap) return;

            if (bridgeConflict) {
                bridgeRemoteVerified = false;
                setBridgePersistentState("EXTERNAL_CONFLICT",
                        "Legacy Bridge health port 18080 is occupied; Buddy will not create a duplicate helper.");
            } else if (!bridgeReady) {
                setBridgePersistentState(bridgeRecovery.canRetry() ? "DEGRADED" : "RETRY_LIMIT_REACHED",
                        bridgeRecovery.canRetry()
                                ? (bridgeSupervisor == null ? "Bridge supervisor unavailable"
                                        : bridgeSupervisor.diagnosticsSummary() + " · lastError=" + bridgeSupervisor.lastError())
                                : "Bridge recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
            }
            if (droidConflict) {
                droidRemoteVerified = false;
                setDroidPersistentState("EXTERNAL_CONFLICT",
                        "One of the legacy Termux DroidMCP ports (33395/38879/44611) is occupied; Buddy stopped only its own duplicate helper.");
            } else if (!droidReady) {
                setDroidPersistentState(droidMcpRecovery.canRetry() ? "DEGRADED" : "RETRY_LIMIT_REACHED",
                        droidMcpRecovery.canRetry()
                                ? (droidMcpSupervisor == null ? "DroidMCP supervisor unavailable"
                                        : droidMcpSupervisor.diagnosticsSummary() + " · lastError=" + droidMcpSupervisor.lastError())
                                : "DroidMCP recovery paused after " + RuntimeRecoveryPolicy.MAX_ATTEMPTS + " attempts; start Buddy again to begin a new recovery cycle.");
            }
            if (legacyMainConflict) {
                setPersistentState("EXTERNAL_CONFLICT",
                        "A legacy Buddy main tunnel is still active; internal main profile is waiting for its ports to be released.");
            } else if (!mainReady) {
                setPersistentState("DEGRADED", supervisor == null
                        ? "Main supervisor unavailable" : supervisor.lastError());
                if (!legacyReaConflict && !reaNeedsBootstrap && recovery != null) {
                    scheduleMainRetry(false);
                }
            }
            if (!legacyMainConflict && reaProfileMismatch) {
                scheduleReaAttempt(0);
            } else {
                long delay = Long.MAX_VALUE;
                if (reaNeedsBootstrap && !legacyReaConflict && reaRecovery.canRetry())
                    delay = Math.min(delay, reaRecovery.peekNextDelayMillis());
                if (!bridgeReady && !bridgeConflict && bridgeRecovery.canRetry())
                    delay = Math.min(delay, bridgeRecovery.peekNextDelayMillis());
                if (!droidReady && !droidConflict && droidMcpRecovery.canRetry())
                    delay = Math.min(delay, droidMcpRecovery.peekNextDelayMillis());
                if (delay != Long.MAX_VALUE) {
                    updateNotification(getString(R.string.runtime_notification_rea_retry,
                            Math.max(1, TimeUnit.MILLISECONDS.toSeconds(delay))));
                    scheduleReaAttempt(delay);
                }
            }
        }, 30, 30, TimeUnit.SECONDS);
    }

    /** The legacy REA-Termux-Android profile uses loopback admin/health port 41145. */
    static boolean hasLegacyReaConflict() {
        return RuntimeHealthProbe.isLoopbackPortOpen(41145);
    }

    private boolean hasLegacyBridgeConflict() {
        return RuntimeHealthProbe.isLoopbackPortOpen(18080);
    }

    private boolean hasLegacyDroidMcpConflict() {
        int[] legacyPorts = {33395, 38879, 44611};
        for (int port : legacyPorts) {
            if (RuntimeHealthProbe.isLoopbackPortOpen(port)) return true;
        }
        return false;
    }

    private boolean hasLegacyMainConflict() {
        int[] legacyPorts = {39073, 8766, 18766, 18767, 18768, 18769};
        for (int port : legacyPorts) {
            if (port != McpServer.PORT && RuntimeHealthProbe.isLoopbackPortOpen(port)) return true;
        }
        return false;
    }

    private void startMonitor() {
        if (monitorTask != null && !monitorTask.isDone()) return;
        monitorTask = executor.scheduleWithFixedDelay(() -> {
            if (stopping || supervisor == null) return;
            boolean legacyMainConflict = hasLegacyMainConflict();
            if (legacyMainConflict) {
                if (supervisor.isReady()) supervisor.stop();
                setPersistentState("EXTERNAL_CONFLICT",
                        "An older Buddy MCP endpoint became active; Buddy stopped only its own duplicate main tunnel.");
                updateNotification(getString(R.string.runtime_notification_external_conflict));
                scheduleAttempt(TimeUnit.SECONDS.toMillis(30));
                return;
            }
            int expectedMainTools = reaChannelConfigured ? 207 : 0;
            boolean processReady = supervisor.isReady();
            boolean mcpDiscovered = processReady && supervisor.isMcpDiscovered(expectedMainTools);
            boolean pollingFresh = processReady && supervisor.isControlPlanePolling(expectedMainTools);
            if (!processReady || !mcpDiscovered || !pollingFresh) mainRemoteVerified = false;
            if (processReady && mcpDiscovered && mainRemoteVerified && pollingFresh) return;
            String message = supervisor.lastError();
            setPersistentState("DEGRADED", supervisor.diagnosticsSummary() + " · reconnectAttempt=" + recovery.failures() + " · lastError=" + message);
            scheduleMainRetry(false);
        }, 15, 15, TimeUnit.SECONDS);
    }

    private void requestStop() {
        stopping = true;
        mainRemoteVerified = false;
        bridgeRemoteVerified = false;
        droidRemoteVerified = false;
        helperLifecycle.markStopping();
        if (monitorTask != null) monitorTask.cancel(true);
        if (retryTask != null) retryTask.cancel(true);
        if (reaMonitorTask != null) reaMonitorTask.cancel(true);
        if (reaRetryTask != null) reaRetryTask.cancel(true);
        if (helperExecutor != null) helperExecutor.shutdownNow();
        if (executor == null) {
            if (supervisor != null) supervisor.stop();
            helperLifecycle.cleanup(() -> {
                if (bridgeSupervisor != null) bridgeSupervisor.stop();
                if (droidMcpSupervisor != null) droidMcpSupervisor.stop();
            });
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        executor.execute(() -> {
            if (monitorTask != null) monitorTask.cancel(true);
            if (retryTask != null) retryTask.cancel(true);
            if (supervisor != null) supervisor.stop();
            helperLifecycle.cleanup(() -> {
                if (bridgeSupervisor != null) bridgeSupervisor.stop();
                if (droidMcpSupervisor != null) droidMcpSupervisor.stop();
            });
            setPersistentState("STOPPED", "Buddy runtime stopped.");
            setBridgePersistentState("STOPPED", "Internal Bridge stopped gracefully.");
            setDroidPersistentState("STOPPED", "Internal read-only DroidMCP stopped gracefully.");
            setReaPersistentState("STOPPED", "REA remains installed inside Buddy's Alpine runtime; its channel stops with Buddy's main tunnel.");
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        });
    }

    private void promoteToForeground(String message) {
        Notification notification = buildNotification(message);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void updateNotification(String message) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification(message));
    }

    private Notification buildNotification(String message) {
        Intent stop = new Intent(this, BuddyRuntimeService.class).setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 7317, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent open = new Intent(this, RuntimeSettingsActivity.class);
        PendingIntent openPending = PendingIntent.getActivity(this, 7318, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.runtime_notification_title))
                .setContentText(message)
                .setContentIntent(openPending)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                        getString(R.string.runtime_notification_stop), stopPending)
                .build();
    }

    private void createChannel() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL,
                    getString(R.string.runtime_notification_channel),
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(getString(R.string.runtime_notification_channel_description));
            manager.createNotificationChannel(channel);
        }
    }

    private void setBridgePersistentState(String state, String detail) {
        getSharedPreferences("runtime", MODE_PRIVATE).edit()
                .putString("bridge_state", state)
                .putString("bridge_detail", detail == null ? "" : detail)
                .putLong("bridge_state_updated_at", System.currentTimeMillis())
                .apply();
    }

    private void setDroidPersistentState(String state, String detail) {
        getSharedPreferences("runtime", MODE_PRIVATE).edit()
                .putString("droidmcp_state", state)
                .putString("droidmcp_detail", detail == null ? "" : detail)
                .putLong("droidmcp_state_updated_at", System.currentTimeMillis())
                .apply();
    }

    private void setReaPersistentState(String state, String detail) {
        getSharedPreferences("runtime", MODE_PRIVATE).edit()
                .putString("rea_state", state)
                .putString("rea_detail", detail == null ? "" : detail)
                .putLong("rea_state_updated_at", System.currentTimeMillis())
                .apply();
    }

    private void setPersistentState(String state, String detail) {
        getSharedPreferences("runtime", MODE_PRIVATE).edit()
                .putString("state", state)
                .putString("detail", detail == null ? "" : detail)
                .putLong("state_updated_at", System.currentTimeMillis())
                .apply();
    }

    private static String safeMessage(Exception e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) return e.getClass().getSimpleName();
        return message.length() > 180 ? message.substring(0, 180) : message;
    }

    @Override public void onDestroy() {
        stopping = true;
        helperLifecycle.markStopping();
        if (monitorTask != null) monitorTask.cancel(true);
        if (retryTask != null) retryTask.cancel(true);
        if (reaMonitorTask != null) reaMonitorTask.cancel(true);
        if (reaRetryTask != null) reaRetryTask.cancel(true);
        if (supervisor != null) supervisor.stop();
        helperLifecycle.cleanup(() -> {
            if (bridgeSupervisor != null) bridgeSupervisor.stop();
            if (droidMcpSupervisor != null) droidMcpSupervisor.stop();
        });
        if (executor != null) executor.shutdownNow();
        if (helperExecutor != null) helperExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
