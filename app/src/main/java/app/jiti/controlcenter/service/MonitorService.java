package app.jiti.controlcenter.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import app.buddy.assistant.BuddyApp;
import app.buddy.assistant.JitiControlCenterActivity;
import app.buddy.assistant.JitiRuntimeController;

import app.jiti.controlcenter.core.ComponentStatus;
import app.jiti.controlcenter.core.DiagnosticEvent;
import app.jiti.controlcenter.core.RuntimeSnapshot;
import app.jiti.controlcenter.storage.EventStore;

/**
 * Foreground monitor restored from the original JITI design. It owns scheduling,
 * notification and bounded WakeLock only. JitiRuntimeController remains the sole
 * owner of process launch, stop and recovery operations.
 */
public final class MonitorService extends Service {
    static final String ACTION_STOP = "app.jiti.controlcenter.action.STOP_MONITOR";
    static final String ACTION_POLL_NOW = "app.jiti.controlcenter.action.POLL_NOW";
    private static final String CHANNEL_ID = "jiti_monitor";
    private static final int NOTIFICATION_ID = 4101;
    private static final long POLL_INTERVAL_MS = 60_000L;
    private static final long WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1000L;

    public static volatile boolean running;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private EventStore eventStore;
    private PowerManager.WakeLock wakeLock;
    private boolean monitoring;
    private boolean inFlight;
    private final MonitorSession monitorSession = new MonitorSession();
    private long monitorSessionToken;
    private boolean pollRequested;
    private String notificationText = "Ожидание первой проверки";

    private final Runnable poll = this::pollOnce;

    @Override public void onCreate() {
        super.onCreate();
        eventStore = new EventStore(this);
        createNotificationChannel();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopMonitoring(true);
            return START_NOT_STICKY;
        }
        if (ACTION_POLL_NOW.equals(action)) {
            if (!monitoring) {
                stopSelf(startId);
                return START_NOT_STICKY;
            }
            requestPoll();
            return START_STICKY;
        }
        if (!notificationsAllowed()) {
            // A repeated start can arrive after notification permission was revoked.
            // Tear down an already-running monitor completely before reporting BLOCKED.
            stopMonitoring(false);
            log("system", "BLOCKED", "POST_NOTIFICATIONS permission or notifications are disabled");
            saveSnapshot("jiti-monitor-service", ComponentStatus.BLOCKED,
                    "Notification permission is required for foreground monitoring", 0);
            return START_NOT_STICKY;
        }
        if (!monitoring) {
            if (!startAsForegroundSafely()) {
                saveSnapshot("jiti-monitor-service", ComponentStatus.BLOCKED,
                        "Android refused foreground service start", 0);
                stopSelf(startId);
                return START_NOT_STICKY;
            }
            monitorSessionToken = monitorSession.begin();
            monitoring = true;
            running = true;
            log("system", "MONITOR_STARTED", "User started embedded Buddy runtime monitoring");
            saveSnapshot("jiti-monitor-service", ComponentStatus.RUNNING, "Foreground monitor active", 0);
            requestPoll();
        } else if (!startAsForegroundSafely()) {
            stopMonitoring(false);
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    private boolean notificationsAllowed() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        return (Build.VERSION.SDK_INT < 33
                || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                && manager != null && manager.areNotificationsEnabled();
    }

    private boolean startAsForegroundSafely() {
        try {
            Notification notification = buildNotification();
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            if (!renewWakeLock()) notificationText = "Мониторинг активен, WakeLock недоступен";
            updateNotification();
            return true;
        } catch (Exception error) {
            log("system", "FOREGROUND_START_FAILED", error.getClass().getSimpleName());
            releaseWakeLock();
            return false;
        }
    }

    private void requestPoll() {
        if (inFlight) {
            pollRequested = true;
            return;
        }
        handler.removeCallbacks(poll);
        handler.post(poll);
    }

    private void pollOnce() {
        if (!monitoring) return;
        if (!notificationsAllowed()) {
            log("system", "BLOCKED", "Notification permission or app notifications were disabled");
            stopMonitoring(true);
            return;
        }
        renewWakeLock();
        if (inFlight) {
            pollRequested = true;
            scheduleNext();
            return;
        }
        inFlight = true;
        final long callbackToken = monitorSessionToken;
        notificationText = "Проверка Buddy Runtime и JITI…";
        updateNotification();
        try {
            JitiRuntimeController controller = ((BuddyApp) getApplication()).jitiRuntimeController();
            controller.monitorNow(new JitiRuntimeController.Listener() {
                @Override public void onProgress(String message) {
                    handler.post(() -> monitorSession.runIfCurrent(callbackToken, () -> {
                        notificationText = "Проверка: " + safeSummary(message, 90);
                        updateNotification();
                    }));
                }
                @Override public void onFinished(boolean allReady) {
                    handler.post(() -> monitorSession.runIfCurrent(callbackToken, () -> {
                        inFlight = false;
                        updateStatusNotification(allReady);
                        if (pollRequested) {
                            pollRequested = false;
                            requestPoll();
                        } else {
                            scheduleNext();
                        }
                    }));
                }
            });
        } catch (Exception error) {
            inFlight = false;
            notificationText = "Ошибка проверки: " + error.getClass().getSimpleName();
            log("system", "MONITOR_CHECK_FAILED", error.getClass().getSimpleName());
            updateNotification();
            scheduleNext();
        }
    }

    private void updateStatusNotification(boolean allReady) {
        RuntimeSnapshot buddy = eventStore.snapshot("buddy-tunnel");
        RuntimeSnapshot bridge = eventStore.snapshot("rea-bridge");
        RuntimeSnapshot droid = eventStore.snapshot("droidmcp");
        notificationText = "Buddy " + status(buddy) + " • Bridge " + status(bridge) + " • DroidMCP " + status(droid);
        saveSnapshot("jiti-monitor-service", ComponentStatus.RUNNING,
                allReady ? "Latest monitor cycle reports all configured profiles ready" : "Latest monitor cycle completed; see component snapshots",
                0);
        updateNotification();
    }

    private String status(RuntimeSnapshot snapshot) {
        return snapshot == null ? "UNKNOWN" : snapshot.status.name();
    }

    private String safeSummary(String value, int limit) {
        String safe = app.jiti.controlcenter.core.SecretRedactor.redact(value == null ? "" : value);
        return safe.length() > limit ? safe.substring(0, limit) : safe;
    }

    private void scheduleNext() {
        if (!monitoring) return;
        renewWakeLock();
        handler.removeCallbacks(poll);
        handler.postDelayed(poll, POLL_INTERVAL_MS);
    }

    private boolean renewWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager power = getSystemService(PowerManager.class);
                if (power == null) return false;
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "buddy:jiti-monitor");
                wakeLock.setReferenceCounted(false);
            }
            if (wakeLock.isHeld()) wakeLock.release();
            wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
            return wakeLock.isHeld();
        } catch (Exception error) {
            log("system", "WAKE_LOCK_UNAVAILABLE", error.getClass().getSimpleName());
            return false;
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) { }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, JitiControlCenterActivity.class);
        PendingIntent content = PendingIntent.getActivity(this, 4102, open,
                PendingIntent.FLAG_UPDATE_CURRENT | immutableFlag());
        Intent stop = new Intent(this, MonitorService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent stopIntent = PendingIntent.getService(this, 4103, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | immutableFlag());
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID) : new Notification.Builder(this);
        return builder.setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("JITI Control Center")
                .setContentText(notificationText)
                .setSubText(wakeLock != null && wakeLock.isHeld()
                        ? "CPU WakeLock активен • остановка освободит его"
                        : "WakeLock недоступен • проверки могут задерживаться")
                .setContentIntent(content)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_media_pause, "Остановить", stopIntent)
                .build();
    }

    private int immutableFlag() {
        return Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
    }

    private void updateNotification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification());
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                "JITI monitoring", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Persistent status for user-started embedded Buddy runtime monitoring");
        manager.createNotificationChannel(channel);
    }

    private void saveSnapshot(String id, ComponentStatus status, String detail, int pid) {
        try {
            if (eventStore != null) eventStore.saveSnapshot(new RuntimeSnapshot(
                    id, status, System.currentTimeMillis(), pid, 0, 0, detail));
        } catch (Exception ignored) { }
    }

    private void log(String component, String type, String message) {
        try {
            if (eventStore != null) eventStore.append(new DiagnosticEvent(
                    System.currentTimeMillis(), component, type,
                    app.jiti.controlcenter.core.SecretRedactor.redact(message)));
        } catch (Exception ignored) { }
    }

    private void stopMonitoring(boolean userInitiated) {
        monitorSession.invalidate();
        monitoring = false;
        running = false;
        inFlight = false;
        pollRequested = false;
        handler.removeCallbacks(poll);
        releaseWakeLock();
        if (userInitiated) {
            log("system", "MONITOR_STOPPED", "User stopped foreground monitoring");
            saveSnapshot("jiti-monitor-service", ComponentStatus.STOPPED, "User stopped foreground monitor", 0);
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        monitorSession.invalidate();
        if (monitoring) {
            log("system", "MONITOR_DESTROYED", "Foreground monitor was destroyed by Android");
            saveSnapshot("jiti-monitor-service", ComponentStatus.UNKNOWN,
                    "Monitor process ended without an explicit user stop", 0);
        }
        monitoring = false;
        running = false;
        handler.removeCallbacksAndMessages(null);
        releaseWakeLock();
        if (eventStore != null) eventStore.close();
        super.onDestroy();
    }

    public static void start(Context context) {
        Intent intent = new Intent(context, MonitorService.class);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
        else context.startService(intent);
    }

    public static void stop(Context context) {
        Intent intent = new Intent(context, MonitorService.class);
        intent.setAction(ACTION_STOP);
        context.startService(intent);
    }

    public static void pollNow(Context context) {
        if (!running) return;
        Intent intent = new Intent(context, MonitorService.class);
        intent.setAction(ACTION_POLL_NOW);
        context.startService(intent);
    }
}
