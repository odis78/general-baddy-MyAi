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
    private RuntimeRecoveryPolicy bridgeRecovery;
    private RuntimeRecoveryPolicy droidMcpRecovery;
    private RuntimeRecoveryPolicy helperOrchestrationRecovery;
    private ScheduledFuture<?> monitorTask;
    private ScheduledFuture<?> retryTask;
    private ScheduledFuture<?> reaMonitorTask;
    private ScheduledFuture<?> reaRetryTask;
    private RuntimeRecoveryPolicy reaRecovery;
    private volatile boolean stopping;
    private final RuntimeLifecycleGate helperLifecycle = new RuntimeLifecycleGate();
    private boolean retryScheduled;
    private boolean reaRetryScheduled;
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
        bridgeRecovery = new RuntimeRecoveryPolicy(2000, 60000);
        droidMcpRecovery = new RuntimeRecoveryPolicy(2000, 60000);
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
        scheduleAttempt(0);
        return START_STICKY;
    }

    private synchronized void scheduleAttempt(long delayMs) {
        if (executor == null || stopping || retryScheduled) return;
        retryScheduled = true;
        retryTask = executor.schedule(() -> {
            synchronized (BuddyRuntimeService.this) { retryScheduled = false; }
            attemptStart();
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private void attemptStart() {
        if (stopping || supervisor == null) return;
        try {
            android.content.SharedPreferences prefs = getSharedPreferences("runtime", MODE_PRIVATE);
            // Start helper recovery before main-route checks so Bridge/Droid can recover if the main tunnel is offline.
            scheduleReaAttempt(0);
            boolean reaPreference = prefs.getBoolean("rea_enabled", true);
            boolean legacyReaConflict = hasLegacyReaConflict();
            boolean reaRuntimeReady = !reaPreference
                    || (!legacyReaConflict && ReaRuntimeInstaller.isReady(this));
            if (RuntimeStartupPolicy.deferMainUntilReaReady(
                    reaPreference, reaRuntimeReady, legacyReaConflict)) {
                setPersistentState("PREPARING_LINUX",
                        "Preparing Buddy's private Alpine/PRoot runtime before opening the main tunnel.");
                if (legacyReaConflict) {
                    setReaPersistentState("EXTERNAL_CONFLICT",
                            "Legacy REA-Termux-Android is still active on port 41145; internal REA waits to avoid duplicate tools.");
                } else {
                    setReaPersistentState("INSTALLING",
                            "Installing and verifying REA 6.5.0 before enabling the main tunnel's rea channel.");
                }
                updateNotification(getString(R.string.runtime_notification_rea_installing,
                        "Preparing internal MCP servers"));
                scheduleReaAttempt(0);
                return;
            }
            // The old Termux main tunnel owns health port 39073; Test220/Test223/Test224 have separate MCP ports.
            // Never duplicate the existing main tunnel identity or mistake this build's own listener for a conflict.
            if (hasLegacyMainConflict()) {
                setPersistentState("EXTERNAL_CONFLICT",
                        "Another Buddy MCP endpoint is already listening; no duplicate main tunnel was started.");
                updateNotification(getString(R.string.runtime_notification_external_conflict));
                scheduleAttempt(TimeUnit.SECONDS.toMillis(30));
                return;
            }
            boolean desiredReaChannel = prefs.getBoolean("rea_enabled", true) && !hasLegacyReaConflict() && ReaRuntimeInstaller.isReady(this);
            if (RuntimeStartupPolicy.shouldRestartForReaChannelChange(
                    supervisor.isProcessAlive(), desiredReaChannel, reaChannelConfigured)) supervisor.stop();
            if (!supervisor.isReady()) mainRemoteVerified = false;
            boolean ready = supervisor.start();
            // Record the profile actually launched before waiting for remote delivery; otherwise retries restart it forever.
            if (supervisor.isProcessAlive()) reaChannelConfigured = desiredReaChannel;
            int expectedMainTools = reaChannelConfigured ? 207 : 0;
            if (ready && !supervisor.isMcpDiscovered(expectedMainTools)) {
                setPersistentState("DEGRADED", supervisor.diagnosticsSummary() + " · MCP initialize/tools/list not yet complete");
                updateNotification(getString(R.string.runtime_notification_retry, 30));
                scheduleAttempt(TimeUnit.SECONDS.toMillis(30));
                return;
            }
            if (ready && !mainRemoteVerified && !supervisor.isRemoteConnected(expectedMainTools)) {
                setPersistentState("CONTROL_PLANE_WAITING",
                        supervisor.diagnosticsSummary() + " · waiting for the first accepted remote response");
                updateNotification(getString(R.string.runtime_notification_retry, 30));
                scheduleAttempt(TimeUnit.SECONDS.toMillis(30));
                return;
            }
            if (ready && !mainRemoteVerified) mainRemoteVerified = true;
            if (ready && !supervisor.isControlPlanePolling(expectedMainTools)) {
                setPersistentState("CONTROL_PLANE_WAITING",
                        supervisor.diagnosticsSummary() + " · prior remote response verified; control-plane polling is not fresh");
                updateNotification(getString(R.string.runtime_notification_retry, 30));
                scheduleAttempt(TimeUnit.SECONDS.toMillis(30));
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
                long delay = recovery.nextDelayMillis();
                if (lastError.contains("occupied by a different Buddy build")) {
                    setPersistentState("EXTERNAL_CONFLICT", lastError);
                    updateNotification(getString(R.string.runtime_notification_external_conflict));
                } else {
                    setPersistentState("WAITING", supervisor.diagnosticsSummary()
                            + " · reconnectAttempt=" + recovery.failures() + " · lastError=" + lastError);
                    updateNotification(getString(R.string.runtime_notification_retry,
                            Math.max(1, TimeUnit.MILLISECONDS.toSeconds(delay))));
                }
                scheduleAttempt(delay);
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
            long delay = recovery.nextDelayMillis();
            updateNotification(getString(R.string.runtime_notification_retry,
                    Math.max(1, TimeUnit.MILLISECONDS.toSeconds(delay))));
            scheduleAttempt(delay);
        }
    }

    private synchronized void scheduleReaAttempt(long delayMs) {
        if (helperExecutor == null || stopping || reaRetryScheduled) return;
        reaRetryScheduled = true;
        reaRetryTask = helperExecutor.schedule(() -> {
            synchronized (BuddyRuntimeService.this) { reaRetryScheduled = false; }
            attemptReaStart();
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private void attemptReaStart() {
        if (stopping || supervisor == null || helperExecutor == null) return;
        android.content.SharedPreferences prefs = getSharedPreferences("runtime", MODE_PRIVATE);
        boolean reaPreference = prefs.getBoolean("rea_enabled", true);
        boolean legacyReaConflictAtStart = hasLegacyReaConflict();
        boolean reaRuntimeReady = false;
        String reaInstallError = "";
        try {
            ReaRuntimeInstaller.ensureReady(getApplicationContext(), message -> {
                if (!stopping) updateNotification(getString(R.string.runtime_notification_rea_installing, message));
            });
            reaRuntimeReady = ReaRuntimeInstaller.isReady(this);
            if (!reaRuntimeReady) reaInstallError = "REA installer completed without a verified ready runtime";
        } catch (Exception reaError) {
            reaInstallError = safeMessage(reaError);
            if (legacyReaConflictAtStart) {
                setReaPersistentState("EXTERNAL_CONFLICT",
                        "Legacy REA-Termux-Android is active; the optional internal REA channel remains withheld. " + reaInstallError);
            } else if (reaPreference) {
                setReaPersistentState("INSTALL_ERROR",
                        "Optional REA installation/probe failed; Buddy, Bridge and DroidMCP recovery will continue independently: " + reaInstallError);
            } else {
                setReaPersistentState("DISABLED", "REA channel is disabled by preference.");
            }
            Log.w(TAG, "Optional REA runtime install failed; continuing independent helper startup: " + reaInstallError);
        }
        if (stopping || Thread.currentThread().isInterrupted()) return;
        boolean desiredReaChannel = reaPreference && reaRuntimeReady && !legacyReaConflictAtStart;
        try {
            boolean mainReadyForReaProfile = supervisor != null && supervisor.isReady();
            boolean reaProfileMismatch = reaChannelConfigured != desiredReaChannel;
            if (reaProfileMismatch) {
                if (RuntimeStartupPolicy.shouldRestartForReaChannelChange(
                        mainReadyForReaProfile, desiredReaChannel, reaChannelConfigured) && executor != null) {
                    executor.execute(() -> {
                        if (stopping || supervisor == null) return;
                        if (supervisor.isReady()) supervisor.stop();
                        reaChannelConfigured = false;
                        scheduleAttempt(0);
                    });
                } else {
                    reaChannelConfigured = false;
                    if (!hasLegacyMainConflict() && !hasLegacyReaConflict()) scheduleAttempt(0);
                }
            }
            // Continue below: Bridge and DroidMCP are independent tunnels and must not wait for the main route.
            try {
                ReaRuntimeInstaller.ensureHelperServers(getApplicationContext());
            } catch (Exception helperError) {
                String detail = safeMessage(helperError);
                setBridgePersistentState("ERROR", "Bridge payload repair failed: " + detail);
                setDroidPersistentState("ERROR", "DroidMCP payload repair failed: " + detail);
                if (hasLegacyReaConflict()) {
                    setReaPersistentState("EXTERNAL_CONFLICT",
                            "Legacy REA-Termux-Android is active on port 41145; internal rea channel remains withheld. Helper payload repair is pending: " + detail);
                } else if (reaPreference && !reaRuntimeReady) {
                    setReaPersistentState("INSTALL_ERROR",
                            "REA installation/probe is still failing independently of helper recovery: " + reaInstallError + " · helper repair: " + detail);
                } else if (desiredReaChannel && reaChannelConfigured) {
                    setReaPersistentState("CHANNEL_CONFIGURED",
                            "REA 6.5.0 remains configured and verified; optional helper payload repair is pending: " + detail);
                } else if (desiredReaChannel) {
                    setReaPersistentState("INSTALL_READY",
                            "REA 6.5.0 is verified; main tunnel channel activation is pending. Helper payload repair: " + detail);
                } else {
                    setReaPersistentState("DISABLED",
                            "Original REA 6.5.0 is installed and verified; its tunnel channel is disabled. Optional helper repair is pending: " + detail);
                }
                scheduleAttempt(0);
                long delay = helperOrchestrationRecovery.nextDelayMillis();
                scheduleReaAttempt(delay);
                return;
            }
            boolean sourceReady = !hasLegacyBridgeConflict();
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
                setBridgePersistentState("EXTERNAL_CONFLICT",
                        "Legacy Bridge health port 18080 is occupied; Buddy stopped only its own duplicate helper.");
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
            if (stopping || Thread.currentThread().isInterrupted()) return;
            boolean droidReady;
            if (hasLegacyDroidMcpConflict()) {
                if (droidMcpSupervisor.isProcessAlive()) droidMcpSupervisor.stop();
                droidRemoteVerified = false;
                setDroidPersistentState("EXTERNAL_CONFLICT",
                        "A legacy Termux DroidMCP port is occupied; Buddy stopped only its own duplicate helper.");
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
            if (stopping || Thread.currentThread().isInterrupted()) return;
            if (bridgeReady && droidReady) {
                bridgeRecovery.reset();
                droidMcpRecovery.reset();
                helperOrchestrationRecovery.reset();
                if (reaRuntimeReady || !reaPreference || hasLegacyReaConflict()) reaRecovery.reset();
                boolean legacyReaConflict = hasLegacyReaConflict();
                if (legacyReaConflict) {
                    setReaPersistentState("EXTERNAL_CONFLICT",
                            "Legacy REA-Termux-Android is still active on port 41145; internal rea channel is withheld to prevent duplicate tools. Bridge and DroidMCP remain independent.");
                } else if (!reaPreference) {
                    setReaPersistentState("DISABLED",
                            "Original REA 6.5.0 is installed and verified; its main-tunnel channel is disabled by preference.");
                } else if (!reaRuntimeReady) {
                    setReaPersistentState("INSTALL_ERROR",
                            "REA 6.5.0 install/probe is not ready; independent Buddy, Bridge and DroidMCP routes continue. " + reaInstallError);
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
                if (reaPreference && !reaRuntimeReady && !legacyReaConflict) {
                    scheduleReaAttempt(reaRecovery.nextDelayMillis());
                }
                startReaMonitor();
            } else {
                long delay = nextHelperRecoveryDelay(
                        bridgeReady, droidReady, reaPreference && !reaRuntimeReady);
                updateNotification(getString(R.string.runtime_notification_rea_retry,
                        Math.max(1, TimeUnit.MILLISECONDS.toSeconds(delay))));
                scheduleReaAttempt(delay);
            }
        } catch (Exception e) {
            if (stopping) return;
            String message = safeMessage(e);
            setBridgePersistentState("ERROR", message);
            setDroidPersistentState("ERROR", message);
            if (reaChannelConfigured) {
                setReaPersistentState("CHANNEL_CONFIGURED",
                        "REA 6.5.0 remains configured in the main tunnel; helper recovery is pending: " + message);
            } else {
                setReaPersistentState("ERROR", message);
            }
            Log.w(TAG, "Buddy-local helper bootstrap failed: " + message);
            long delay = helperOrchestrationRecovery.nextDelayMillis();
            updateNotification(getString(R.string.runtime_notification_rea_retry,
                    Math.max(1, TimeUnit.MILLISECONDS.toSeconds(delay))));
            scheduleReaAttempt(delay);
        }
    }


    private long nextHelperRecoveryDelay(boolean bridgeReady, boolean droidReady, boolean reaNeedsRecovery) {
        long delay = Long.MAX_VALUE;
        if (bridgeReady) bridgeRecovery.reset();
        else delay = Math.min(delay, hasLegacyBridgeConflict()
                ? TimeUnit.SECONDS.toMillis(30) : bridgeRecovery.nextDelayMillis());
        if (droidReady) droidMcpRecovery.reset();
        else delay = Math.min(delay, hasLegacyDroidMcpConflict()
                ? TimeUnit.SECONDS.toMillis(30) : droidMcpRecovery.nextDelayMillis());
        if (reaNeedsRecovery) {
            delay = Math.min(delay, hasLegacyReaConflict()
                    ? TimeUnit.SECONDS.toMillis(30) : reaRecovery.nextDelayMillis());
        } else {
            reaRecovery.reset();
        }
        if (delay == Long.MAX_VALUE) return helperOrchestrationRecovery.nextDelayMillis();
        return Math.min(delay, helperOrchestrationRecovery.peekNextDelayMillis());
    }

    private long peekHelperRecoveryDelay(boolean bridgeReady, boolean droidReady) {
        long delay = helperOrchestrationRecovery.peekNextDelayMillis();
        if (!bridgeReady) delay = Math.min(delay, hasLegacyBridgeConflict()
                ? TimeUnit.SECONDS.toMillis(30) : bridgeRecovery.peekNextDelayMillis());
        if (!droidReady) delay = Math.min(delay, hasLegacyDroidMcpConflict()
                ? TimeUnit.SECONDS.toMillis(30) : droidMcpRecovery.peekNextDelayMillis());
        return delay;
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
                setReaPersistentState("DEGRADED",
                        "REA 6.5.0 is not currently live-verified; internal recovery is continuing.");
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
                setBridgePersistentState("DEGRADED", bridgeSupervisor == null
                        ? "Bridge supervisor unavailable"
                        : bridgeSupervisor.diagnosticsSummary() + " · lastError=" + bridgeSupervisor.lastError());
            }
            if (droidConflict) {
                droidRemoteVerified = false;
                setDroidPersistentState("EXTERNAL_CONFLICT",
                        "One of the legacy Termux DroidMCP ports (33395/38879/44611) is occupied; Buddy stopped only its own duplicate helper.");
            } else if (!droidReady) {
                setDroidPersistentState("DEGRADED", droidMcpSupervisor == null
                        ? "DroidMCP supervisor unavailable"
                        : droidMcpSupervisor.diagnosticsSummary() + " · lastError=" + droidMcpSupervisor.lastError());
            }
            if (legacyMainConflict) {
                setPersistentState("EXTERNAL_CONFLICT",
                        "A legacy Buddy main tunnel is still active; internal main profile is waiting for its ports to be released.");
            } else if (!mainReady) {
                setPersistentState("DEGRADED", supervisor == null
                        ? "Main supervisor unavailable" : supervisor.lastError());
                if (!legacyReaConflict && !reaNeedsBootstrap && recovery != null) {
                    scheduleAttempt(recovery.nextDelayMillis());
                }
            }
            if (reaNeedsBootstrap) {
                long delay = legacyReaConflict
                        ? helperOrchestrationRecovery.peekNextDelayMillis()
                        : reaRecovery.peekNextDelayMillis();
                if (!bridgeReady || !droidReady) {
                    delay = Math.min(delay, peekHelperRecoveryDelay(bridgeReady, droidReady));
                }
                scheduleReaAttempt(delay);
            } else if (!legacyMainConflict && !legacyReaConflict && reaProfileMismatch) {
                scheduleReaAttempt(0);
            } else if (!bridgeReady || !droidReady) {
                scheduleReaAttempt(peekHelperRecoveryDelay(bridgeReady, droidReady));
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
            if (supervisor.isReady() && supervisor.isMcpDiscovered(expectedMainTools)
                    && mainRemoteVerified && supervisor.isControlPlanePolling(expectedMainTools)) return;
            String message = supervisor.lastError();
            setPersistentState("DEGRADED", supervisor.diagnosticsSummary() + " · reconnectAttempt=" + recovery.failures() + " · lastError=" + message);
            long delay = recovery.nextDelayMillis();
            updateNotification(getString(R.string.runtime_notification_retry,
                    Math.max(1, TimeUnit.MILLISECONDS.toSeconds(delay))));
            scheduleAttempt(delay);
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
