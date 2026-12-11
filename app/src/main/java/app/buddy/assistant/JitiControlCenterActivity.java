package app.buddy.assistant;

import android.Manifest;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Environment;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Switch;

import java.text.SimpleDateFormat;
import java.io.BufferedReader;
import java.io.FileReader;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import app.jiti.controlcenter.core.ComponentRegistry;
import app.jiti.controlcenter.core.ComponentSpec;
import app.jiti.controlcenter.core.ComponentStatus;
import app.jiti.controlcenter.core.DiagnosticEvent;
import app.jiti.controlcenter.core.EvidenceStatus;
import app.jiti.controlcenter.core.RuntimeSnapshot;
import app.jiti.controlcenter.core.SecretRedactor;
import app.jiti.controlcenter.core.ToolCatalog;
import app.jiti.controlcenter.core.ToolSpec;
import app.jiti.controlcenter.storage.EventStore;
import app.jiti.controlcenter.service.MonitorService;

/** Full JITI Control Center screen embedded in Buddy; all runtime actions use the internal Buddy controller. */
public final class JitiControlCenterActivity extends Screen {
    private static final int BG = 0xFF10151D;
    private static final int CARD = 0xFF1B2430;
    private static final int FG = 0xFFF1F5F9;
    private static final int MUTED = 0xFF9AA8B8;
    private static final int AMBER = 0xFFFFC46B;
    private static final int GREEN = 0xFF7DD3A7;
    private static final int REQUEST_NOTIFICATIONS = 4201;
    private static final long UI_REFRESH_MS = 15_000L;

    private final ComponentRegistry registry = app.jiti.controlcenter.core.EmbeddedBuddyRegistry.create();
    private final Map<String, TextView> liveStatusViews = new HashMap<>();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private EventStore eventStore;
    private LinearLayout page;
    private TextView summary;
    private TextView runtimeStatusView;
    private TextView buddyControlStatusView;
    private TextView diagnostics;
    private TextView eventLogView;
    private Button runtimeCheckButton;
    private Button monitorStartButton;
    private Button monitorStopButton;
    private Button buddyStartButton;
    private Button buddyStopButton;
    private Button buddyRestartButton;
    private Button checkButton;
    private Button startButton;
    private Button restartButton;
    private Button stopButton;
    private Button storageAccessButton;
    private Switch autoRecoverySwitch;
    private boolean diagnosticsInFlight;
    private boolean buddyOperationInFlight;

    private final Runnable refreshRunnable = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            refreshEventLog();
            refreshRuntimeControls();
            refreshRegistry();
            uiHandler.postDelayed(this, UI_REFRESH_MS);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        eventStore = new EventStore(this);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        refreshAll();
        uiHandler.removeCallbacks(refreshRunnable);
        uiHandler.postDelayed(refreshRunnable, UI_REFRESH_MS);
    }

    @Override protected void onPause() {
        uiHandler.removeCallbacks(refreshRunnable);
        super.onPause();
    }

    @Override protected void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        if (eventStore != null) eventStore.close();
        super.onDestroy();
    }

    private void render() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(22), dp(18), dp(28));
        scroll.addView(page);

        page.addView(text("JITI CONTROL CENTER", 22, FG, true));
        addTop(page, text("Реестр инфраструктуры • встроенная версия Buddy", 13, MUTED, false), 5);
        addCard(page, text("JITI сохранён внутри Buddy. Существующая Buddy AccessibilityService и Buddy MCP остаются единственными Android/MCP-хостами. Управление туннелями выполняется только внутренним фиксированным runtime-контроллером. Termux RUN_COMMAND не используется.", 13, AMBER, true), 12);

        addSection(page, "Управление системой");
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        checkButton = button("Проверить всё");
        checkButton.setOnClickListener(v -> checkAll());
        controls.addView(checkButton, matchWrap());
        startButton = button("Запустить всё");
        startButton.setOnClickListener(v -> startAll());
        controls.addView(startButton, matchWrap());
        restartButton = button("Перезапустить всё");
        restartButton.setOnClickListener(v -> confirmRestartAll());
        controls.addView(restartButton, matchWrap());
        stopButton = button("Остановить всё");
        stopButton.setOnClickListener(v -> confirmStopAll());
        controls.addView(stopButton, matchWrap());
        autoRecoverySwitch = new Switch(this);
        autoRecoverySwitch.setText("Автовосстановление трёх профилей");
        autoRecoverySwitch.setTextColor(FG);
        JitiRuntimeController initialController = currentController();
        autoRecoverySwitch.setEnabled(initialController != null);
        autoRecoverySwitch.setChecked(initialController != null && initialController.isAutoRecoveryEnabled());
        autoRecoverySwitch.setOnCheckedChangeListener((view, checked) -> {
            JitiRuntimeController controller = currentController();
            if (controller != null) controller.setAutoRecovery(checked);
        });
        addTop(controls, autoRecoverySwitch, 10);
        addCard(page, controls, 8);
        summary = text("Контроллер JITI принадлежит процессу Buddy, а не циклу подключения AccessibilityService.", 12, MUTED, false);
        addCard(page, summary, 8);

        addSection(page, "Подключение Buddy Runtime");
        runtimeStatusView = text("Состояние ещё не проверено.", 12, MUTED, false);
        addCard(page, runtimeStatusView, 8);
        runtimeCheckButton = button("Безопасная проверка Buddy Runtime");
        runtimeCheckButton.setOnClickListener(v -> runRuntimeDiagnostics());
        addCard(page, runtimeCheckButton, 8);
        Button settings = button("Настройки JITI");
        settings.setOnClickListener(v -> openAppSettings());
        addCard(page, settings, 6);

        LinearLayout monitorRow = new LinearLayout(this);
        monitorStartButton = button("Запустить мониторинг");
        monitorStartButton.setOnClickListener(v -> requestNotificationAndStart());
        monitorStopButton = button("Остановить мониторинг");
        monitorStopButton.setOnClickListener(v -> MonitorService.stop(this));
        monitorRow.addView(monitorStartButton, new LinearLayout.LayoutParams(0, dp(48), 1f));
        monitorRow.addView(monitorStopButton, new LinearLayout.LayoutParams(0, dp(48), 1f));
        addCard(page, monitorRow, 6);
        addTop(page, text("Фоновый мониторинг использует отдельный foreground service, проверяет состояние каждые 60 секунд и удерживает ограниченный по времени WakeLock. Остановка мониторинга снимает WakeLock.", 11, MUTED, false), 6);

        buddyControlStatusView = text("Управление Buddy Tunnel Client ожидает проверки runtime и запуска мониторинга.", 11, MUTED, false);
        addCard(page, buddyControlStatusView, 8);
        LinearLayout buddyRow1 = new LinearLayout(this);
        buddyStartButton = button("Запустить Buddy");
        buddyStartButton.setOnClickListener(v -> startBuddyTunnel());
        buddyStopButton = button("Остановить Buddy");
        buddyStopButton.setOnClickListener(v -> confirmStopBuddyTunnel());
        buddyRow1.addView(buddyStartButton, new LinearLayout.LayoutParams(0, dp(48), 1f));
        buddyRow1.addView(buddyStopButton, new LinearLayout.LayoutParams(0, dp(48), 1f));
        addCard(page, buddyRow1, 6);
        buddyRestartButton = button("Перезапустить Buddy");
        buddyRestartButton.setOnClickListener(v -> confirmRestartBuddyTunnel());
        addCard(page, buddyRestartButton, 6);

        addSection(page, "Внутренний runtime Buddy");
        Button key = button("Настроить Control Plane API Key");
        key.setOnClickListener(v -> startActivity(new Intent(this, ControlPlaneKeyActivity.class)));
        addCard(page, key, 8);
        storageAccessButton = button("Разрешить доступ ко всем файлам для DroidMCP");
        storageAccessButton.setOnClickListener(v -> openAllFilesSettings());
        addCard(page, storageAccessButton, 8);
        addTop(page, text("Control Plane API Key хранится зашифрованным в Android Keystore. Разрешение доступа ко всем файлам требуется только read-only DroidMCP и не заменяет Buddy Accessibility.", 12, MUTED, false), 6);

        addSection(page, "Реестр компонентов (" + registry.all().size() + ")");
        String category = "";
        for (ComponentSpec item : registry.all()) {
            if (!item.category.equals(category)) {
                category = item.category;
                addTop(page, text(category.toUpperCase(Locale.ROOT), 11, MUTED, true), 14);
            }
            addComponentCard(item);
        }

        addSection(page, "Каталог MCP-функций (" + ToolCatalog.baseCount()
                + " базовых + " + ToolCatalog.optionalCount() + " браузерных)");
        addCard(page, text("Каталог отражает исходный контракт JITI. Базовые и дополнительные функции показаны отдельно. Наличие имени в исходном каталоге не считается доказательством публикации инструмента текущим Buddy MCP: для этого требуется отдельный authenticated tools/list.", 12, MUTED, false), 8);
        String currentToolGroup = "";
        StringBuilder toolNames = new StringBuilder();
        for (ToolSpec tool : ToolCatalog.all()) {
            if (!tool.group.equals(currentToolGroup)) {
                if (toolNames.length() > 0) addCard(page, text(toolNames.toString(), 12, FG, false), 6);
                currentToolGroup = tool.group;
                toolNames = new StringBuilder(currentToolGroup).append(":\n");
            }
            if (toolNames.charAt(toolNames.length() - 1) != '\n') toolNames.append(", ");
            toolNames.append(tool.name);
            if (tool.risk == ToolSpec.Risk.PRIVILEGED) toolNames.append(" [PRIVILEGED]");
            else if (tool.risk == ToolSpec.Risk.SENSITIVE_READ) toolNames.append(" [SENSITIVE]");
        }
        if (toolNames.length() > 0) addCard(page, text(toolNames.toString(), 12, FG, false), 6);

        addSection(page, "Диагностика");
        diagnostics = text("Проверка ещё не запускалась.", 12, MUTED, false);
        addCard(page, diagnostics, 8);

        addSection(page, "Журнал событий");
        eventLogView = text(buildEventLog(), 11, MUTED, false);
        addCard(page, eventLogView, 8);
        setContentView(scroll);
        refreshAll();
    }

    private void checkAll() {
        JitiRuntimeController controller = currentController();
        if (controller == null) {
            diagnostics.setText("Внутренний контроллер JITI недоступен.");
            return;
        }
        setMainButtons(false);
        diagnostics.setText("Выполняются read-only проверки всех внутренних компонентов…");
        controller.checkAll(new JitiRuntimeController.Listener() {
            @Override public void onProgress(String message) {
                runOnUiThread(() -> { if (isFinishing() || isDestroyed()) return; diagnostics.setText(message); });
            }
            @Override public void onFinished(boolean allReady) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    diagnostics.setText(allReady ? "Все настроенные профили прошли полную проверку." :
                            "Проверка завершена. Смотри live-состояния и журнал событий.");
                    setMainButtons(true);
                    refreshAll();
                });
            }
        });
    }

    private void startAll() {
        runControllerAction("start", (controller, listener) -> controller.startAll(listener));
    }

    private void confirmRestartAll() {
        new AlertDialog.Builder(this)
                .setTitle("Перезапустить компоненты?")
                .setMessage("Buddy остановит только принадлежащие ему процессы с подтверждённой идентичностью. Если хотя бы один процесс не завершится после SIGTERM или его идентичность нельзя будет подтвердить, запуск новой последовательности будет отменён. SIGKILL не используется.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Перезапустить", (dialog, which) ->
                        runControllerAction("restart", (controller, listener) -> controller.restartAll(listener, true)))
                .show();
    }

    private void confirmStopAll() {
        new AlertDialog.Builder(this)
                .setTitle("Остановить компоненты?")
                .setMessage("Будут остановлены только процессы с подтверждённой идентичностью, принадлежащие Buddy. Используется SIGTERM. Если процесс не завершится, он останется отмеченным как ошибка, без принудительного SIGKILL.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Остановить", (dialog, which) ->
                        runControllerAction("stop", (controller, listener) -> controller.stopAll(listener, true)))
                .show();
    }

    private void startBuddyTunnel() {
        runControllerAction("Buddy Tunnel start", (controller, listener) -> controller.startBuddyTunnel(listener));
    }

    private void confirmStopBuddyTunnel() {
        new AlertDialog.Builder(this)
                .setTitle("Остановить Buddy Tunnel Client?")
                .setMessage("Будет отправлен SIGTERM только процессу с повторно подтверждёнными PID, executable и конфигурацией Buddy. Buddy Tunnel будет исключён из автовосстановления, остальные профили сохранят свои настройки. При неуспешной проверке сигнал не отправляется. SIGKILL запрещён.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Остановить", (dialog, which) ->
                        runControllerAction("Buddy Tunnel stop", (controller, listener) -> controller.stopBuddyTunnel(listener, true)))
                .show();
    }

    private void confirmRestartBuddyTunnel() {
        new AlertDialog.Builder(this)
                .setTitle("Перезапустить Buddy Tunnel Client?")
                .setMessage("Сначала выполняется безопасная остановка с SIGTERM и проверкой идентичности. Новый процесс запускается только после подтверждения STOPPED.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Перезапустить", (dialog, which) ->
                        runControllerAction("Buddy Tunnel restart",
                                (controller, listener) -> controller.restartProfile("buddy-tunnel", listener, true)))
                .show();
    }

    private interface ControllerAction {
        void run(JitiRuntimeController controller, JitiRuntimeController.Listener listener);
    }

    private void runControllerAction(String action, ControllerAction operation) {
        if (buddyOperationInFlight) {
            diagnostics.setText("Операция уже выполняется. Повторная команда заблокирована.");
            return;
        }
        JitiRuntimeController controller = currentController();
        if (controller == null) {
            summary.setText("Внутренний JITI controller недоступен.");
            return;
        }
        buddyOperationInFlight = true;
        setMainButtons(false);
        refreshRuntimeControls();
        diagnostics.setText("Выполняется: " + action);
        operation.run(controller, new JitiRuntimeController.Listener() {
            @Override public void onProgress(String message) {
                runOnUiThread(() -> { if (isFinishing() || isDestroyed()) return; diagnostics.setText(SecretRedactor.redact(message)); });
            }
            @Override public void onFinished(boolean success) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    diagnostics.setText(action + (success ? ": операция подтверждена." :
                            ": операция завершена не полностью. Проверь live-состояния и журнал."));
                    buddyOperationInFlight = false;
                    setMainButtons(true);
                    refreshAll();
                    MonitorService.pollNow(JitiControlCenterActivity.this);
                });
            }
        });
    }

    private void runRuntimeDiagnostics() {
        if (diagnosticsInFlight) return;
        diagnosticsInFlight = true;
        runtimeCheckButton.setEnabled(false);
        diagnostics.setText("Проверяются Buddy Linux, pinned Tunnel Client, Buddy MCP, внутренние профили и локальная готовность REA. Работа выполняется в фоне; секреты не выводятся.");
        new Thread(() -> {
            StringBuilder report = new StringBuilder();
            report.append("Android package: ").append(getPackageName()).append('\n');
            report.append("Android UID: ").append(android.os.Process.myUid()).append('\n');
            report.append("Buddy app version: ").append(BuildInfo.VERSION).append(" (").append(BuildInfo.VERSION_CODE).append(")").append('\n');
            boolean linux = Linux.installed(this);
            saveProbeSnapshot("buddy-linux", linux ? ComponentStatus.AVAILABLE : ComponentStatus.UNAVAILABLE,
                    linux ? "Buddy Alpine/PRoot installed" : "Buddy Alpine/PRoot not installed");
            report.append("Buddy Linux / Alpine: ").append(linux ? "INSTALLED" : "UNAVAILABLE").append('\n');

            boolean binary = false;
            try {
                java.io.File file = RuntimeBinaryLocator.locate(this);
                binary = true;
                report.append("Tunnel Client: v0.0.19 PINNED • ").append(file.getName()).append('\n');
                report.append("Tunnel Client SHA-256: ").append(RuntimeBinaryLocator.EXPECTED_SHA256).append('\n');
            } catch (Exception error) {
                report.append("Tunnel Client: UNAVAILABLE • ").append(error.getClass().getSimpleName()).append('\n');
            }
            saveProbeSnapshot("tunnel-client", binary ? ComponentStatus.AVAILABLE : ComponentStatus.UNAVAILABLE,
                    binary ? "Pinned Android ARM64 CGO binary SHA-256 verified" : "Pinned Tunnel Client binary unavailable or hash mismatch");

            try {
                java.io.File proot = RuntimeBinaryLocator.locateProot(this);
                report.append("Bundled PRoot: AVAILABLE • ").append(proot.getName()).append('\n');
            } catch (Exception error) {
                report.append("Bundled PRoot: UNAVAILABLE • ").append(error.getClass().getSimpleName()).append('\n');
            }
            java.io.File alpineRelease = new java.io.File(Linux.root(this), "etc/alpine-release");
            String alpineVersion = readBoundedText(alpineRelease, 128);
            report.append("Alpine release: ").append(alpineVersion.isEmpty() ? "UNKNOWN" : alpineVersion).append('\n');
            report.append("Legacy ~/bin/tunnels / Termux RUN_COMMAND: NOT USED • fixed internal Java lifecycle API\n");
            boolean mcp = RuntimeHealthProbe.isBuddyMcpAvailable(this);
            saveProbeSnapshot("buddy-mcp", mcp ? ComponentStatus.READY : ComponentStatus.NOT_READY,
                    mcp ? "Authenticated Buddy MCP initialize/tools/list/ping passed on 127.0.0.1:8766"
                            : "Authenticated Buddy MCP probe did not pass");
            report.append("Buddy MCP 8766 authenticated initialize/tools/list/ping: ").append(mcp ? "READY" : "NOT READY").append('\n');
            report.append("Compatibility listener 8765: ").append(RuntimeHealthProbe.isLoopbackPortOpen(8765) ? "OPEN" : "CLOSED").append('\n');

            boolean key = Secrets.has(this, "tunnel_control_plane_api_key")
                    && Secrets.get(this, "tunnel_control_plane_api_key") != null;
            saveProbeSnapshot("control-plane-key", key ? ComponentStatus.AVAILABLE : ComponentStatus.BLOCKED,
                    key ? "Encrypted credential is readable from Android Keystore" : "Control Plane key is not available");
            report.append("Control Plane API Key: ").append(key ? "ENCRYPTED IN ANDROID KEYSTORE" : "MISSING").append('\n');

            boolean rea = ReaRuntimeInstaller.isReady(this);
            saveProbeSnapshot("rea-mcp", rea ? ComponentStatus.AVAILABLE : ComponentStatus.UNAVAILABLE,
                    rea ? "Pinned REA local runtime probe passed; remote delivery is checked separately" : "REA local runtime is not ready");
            report.append("REA channel local 207-tool/6-prompt probe: ").append(rea ? "PASSED" : "NOT READY").append('\n');
            boolean legacyRea = LegacyRuntimeConflictDetector.hasLegacyReaConflict();
            report.append("Legacy REA tunnel conflict: ").append(legacyRea ? "DETECTED, channel withheld" : "NOT DETECTED").append('\n');

            appendProfileFileState(report, "Buddy main", "runtime/tunnel-client/buddy-myai.yaml");
            appendProfileFileState(report, "Bridge", "runtime/bridge-tunnel/stdio-mcp.yaml");
            appendProfileFileState(report, "DroidMCP", "runtime/droidmcp-tunnel/stdio-mcp.yaml");

            JitiRuntimeController controller = currentController();
            if (controller == null) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    diagnostics.setText(report.append("JITI controller: UNAVAILABLE").toString());
                    diagnosticsInFlight = false;
                    runtimeCheckButton.setEnabled(true);
                    refreshAll();
                });
                return;
            }
            controller.checkAll(new JitiRuntimeController.Listener() {
                @Override public void onProgress(String message) {
                    runOnUiThread(() -> { if (isFinishing() || isDestroyed()) return; summary.setText(SecretRedactor.redact(message)); });
                }
                @Override public void onFinished(boolean allReady) {
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        report.append("Live profile/process inventory:\\n");
                        appendProfileSnapshot(report, "buddy-linux");
                        appendProfileSnapshot(report, "tunnel-client");
                        appendProfileSnapshot(report, "control-plane-key");
                        appendProfileSnapshot(report, "rea-mcp");
                        appendProfileSnapshot(report, "buddy-tunnel");
                        appendProfileSnapshot(report, "rea-bridge");
                        appendProfileSnapshot(report, "droidmcp");
                        appendProfileSnapshot(report, "rea-android");
                        appendProfileSnapshot(report, "buddy-mcp");
                        diagnostics.setText(report.append("Profile health/MCP/remote-delivery check: ")
                                .append(allReady ? "ALL READY" : "PARTIAL / NOT READY").toString());
                        diagnosticsInFlight = false;
                        runtimeCheckButton.setEnabled(true);
                        refreshAll();
                    });
                }
            });
        }, "jiti-runtime-diagnostics").start();
    }

    private void appendProfileFileState(StringBuilder report, String label, String relativePath) {
        java.io.File file = new java.io.File(getFilesDir(), relativePath);
        report.append(label).append(" profile: ").append(file.isFile() ? "CONFIG PRESENT" : "CONFIG MISSING")
                .append(" • ").append(relativePath).append('\n');
        if (!file.isFile() || file.length() > 262_144L) return;
        java.util.Set<String> safeKeys = new java.util.HashSet<>(java.util.Arrays.asList(
                "server_url", "server-url", "url", "endpoint", "listen", "port", "transport", "channel", "protocol"));
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            int emitted = 0;
            while ((line = reader.readLine()) != null && emitted < 24) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).trim().replace("\\\"", "").replace("'", "");
                String lower = key.toLowerCase(Locale.ROOT);
                if (!safeKeys.contains(lower) || lower.matches(".*(token|auth|secret|password|key).*")) continue;
                String value = line.substring(colon + 1).trim();
                if (value.isEmpty()) continue;
                report.append("  ").append(key).append(": ")
                        .append(SecretRedactor.redact(value)).append('\n');
                emitted++;
            }
        } catch (Exception ignored) {
            report.append("  endpoint audit: UNREADABLE\n");
        }
    }

    private String readBoundedText(java.io.File file, int maxBytes) {
        if (file == null || !file.isFile() || file.length() > maxBytes) return "";
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line = reader.readLine();
            return line == null ? "" : SecretRedactor.redact(line.trim());
        } catch (Exception ignored) {
            return "";
        }
    }

    private void appendProfileSnapshot(StringBuilder report, String id) {
        RuntimeSnapshot snapshot = eventStore.snapshot(id);
        if (snapshot == null) {
            report.append(id).append(": UNKNOWN • no live snapshot\n");
            return;
        }
        report.append(id).append(": ").append(snapshot.status)
                .append(" • pid=").append(snapshot.pid)
                .append(" • ").append(SecretRedactor.redact(snapshot.detail)).append('\n');
    }

    private void saveProbeSnapshot(String id, ComponentStatus status, String detail) {
        if (eventStore == null) return;
        try {
            RuntimeSnapshot previous = eventStore.snapshot(id);
            int errors = previous == null ? 0 : previous.errorCount;
            boolean failure = status == ComponentStatus.ERROR || status == ComponentStatus.NOT_READY
                    || status == ComponentStatus.BLOCKED || status == ComponentStatus.UNAVAILABLE;
            if (failure && (previous == null || previous.status != status || !detail.equals(previous.detail))) errors++;
            eventStore.saveSnapshot(new RuntimeSnapshot(id, status, System.currentTimeMillis(), 0,
                    errors, previous == null ? 0 : previous.retryCount, detail));
            eventStore.append(new DiagnosticEvent(System.currentTimeMillis(), id,
                    failure ? "PROBE_FAILED" : "PROBE_OK", detail));
        } catch (Exception ignored) { }
    }

    private void requestNotificationAndStart() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
            return;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null || !manager.areNotificationsEnabled()) {
            Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            intent.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(intent);
            return;
        }
        MonitorService.start(this);
        refreshRuntimeControls();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATIONS) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                requestNotificationAndStart();
            } else {
                log("system", "NOTIFICATION_PERMISSION_DENIED", "Foreground monitoring was not started");
                refreshEventLog();
            }
        }
    }

    private void openAppSettings() {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()));
        startActivity(intent);
    }

    private void openAllFilesSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception unavailable) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
            catch (Exception ignored) { diagnostics.setText("Android не открыл экран разрешения доступа ко всем файлам."); }
        }
    }

    private void checkComponent(String componentId) {
        JitiRuntimeController controller = currentController();
        if (controller == null) return;
        diagnostics.setText("Live-проверка " + componentId + "…");
        controller.checkAll(new JitiRuntimeController.Listener() {
            @Override public void onProgress(String message) {
                runOnUiThread(() -> diagnostics.setText(SecretRedactor.redact(message)));
            }
            @Override public void onFinished(boolean allReady) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    diagnostics.setText("Live-проверка завершена: " + componentId);
                    refreshAll();
                });
            }
        });
    }

    private void confirmRestartComponent(ComponentSpec item) {
        if (!isRuntimeProfile(item.id)) return;
        new AlertDialog.Builder(this)
                .setTitle("Перезапустить " + item.title + "?")
                .setMessage("Операция ограничена фиксированным профилем. Сначала проверяется идентичность процесса, отправляется SIGTERM, и запуск разрешается только после подтверждённой остановки. SIGKILL не используется.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Перезапустить", (dialog, which) ->
                        runControllerAction(item.id + " restart",
                                (controller, listener) -> controller.restartProfile(item.id, listener, true)))
                .show();
    }

    private boolean isRuntimeProfile(String id) {
        return "buddy-tunnel".equals(id) || "rea-bridge".equals(id) || "droidmcp".equals(id);
    }

    private JitiRuntimeController currentController() {
        return ((BuddyApp) getApplication()).jitiRuntimeController();
    }

    private void setMainButtons(boolean enabled) {
        if (checkButton != null) checkButton.setEnabled(enabled && !buddyOperationInFlight);
        if (startButton != null) startButton.setEnabled(enabled && !buddyOperationInFlight);
        if (restartButton != null) restartButton.setEnabled(enabled && !buddyOperationInFlight);
        if (stopButton != null) stopButton.setEnabled(enabled && !buddyOperationInFlight);
    }

    private void refreshRuntimeControls() {
        if (isFinishing() || isDestroyed()) return;
        RuntimeSnapshot linuxSnapshot = eventStore.snapshot("buddy-linux");
        RuntimeSnapshot binarySnapshot = eventStore.snapshot("tunnel-client");
        RuntimeSnapshot mcpSnapshot = eventStore.snapshot("buddy-mcp");
        boolean linux = freshAnd(linuxSnapshot, ComponentStatus.AVAILABLE);
        boolean binary = freshWithin(binarySnapshot, ComponentStatus.AVAILABLE, 24L * 60L * 60L * 1000L);
        boolean mcp = freshAnd(mcpSnapshot, ComponentStatus.READY);
        boolean key = Secrets.has(this, "tunnel_control_plane_api_key");
        boolean monitor = MonitorService.running;
        if (runtimeStatusView != null) {
            runtimeStatusView.setText("Buddy Linux: " + snapshotStatus(linuxSnapshot)
                    + " • Tunnel Client: " + snapshotStatus(binarySnapshot)
                    + " • Buddy MCP: " + snapshotStatus(mcpSnapshot)
                    + " • Control Plane key: " + (key ? "STORED" : "UNKNOWN / MISSING")
                    + " • Monitor: " + (monitor ? "RUNNING" : "STOPPED"));
            runtimeStatusView.setTextColor(linux && binary && mcp ? GREEN : AMBER);
        }
        if (runtimeCheckButton != null) runtimeCheckButton.setEnabled(!diagnosticsInFlight);
        if (monitorStartButton != null) monitorStartButton.setEnabled(!monitor);
        if (monitorStopButton != null) monitorStopButton.setEnabled(monitor);
        boolean controlsReady = binary && monitor && !buddyOperationInFlight;
        boolean canStart = controlsReady && linux && mcp && key;
        if (buddyStartButton != null) buddyStartButton.setEnabled(canStart);
        if (buddyStopButton != null) buddyStopButton.setEnabled(controlsReady);
        if (buddyRestartButton != null) buddyRestartButton.setEnabled(canStart);
        if (buddyControlStatusView != null) {
            String state = buddyOperationInFlight ? "Операция Buddy уже выполняется."
                    : !linux ? "Buddy Linux не подтверждён последней проверкой."
                    : !binary ? "Pinned Tunnel Client runtime не подтверждён последней SHA-256 проверкой."
                    : !monitor ? "Сначала запусти фоновый мониторинг."
                    : !mcp || !key ? "Запуск и перезапуск требуют готового Buddy MCP и сохранённого Control Plane API Key. Безопасная остановка остаётся доступной."
                    : "Управление Buddy Tunnel Client доступно. Каждая команда проверяет фиксированный профиль и process identity.";
            buddyControlStatusView.setText(state);
            buddyControlStatusView.setTextColor(controlsReady ? GREEN : AMBER);
        }
        if (storageAccessButton != null) storageAccessButton.setVisibility(
                Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager() ? View.GONE : View.VISIBLE);
        if (autoRecoverySwitch != null) autoRecoverySwitch.setEnabled(monitor && currentController() != null);
    }

    private boolean freshAnd(RuntimeSnapshot snapshot, ComponentStatus expected) {
        return snapshot != null && snapshot.status == expected
                && System.currentTimeMillis() - snapshot.checkedAtEpochMillis <= 120_000L;
    }

    private boolean freshWithin(RuntimeSnapshot snapshot, ComponentStatus expected, long maxAgeMillis) {
        return snapshot != null && snapshot.status == expected
                && System.currentTimeMillis() - snapshot.checkedAtEpochMillis <= maxAgeMillis;
    }

    private String snapshotStatus(RuntimeSnapshot snapshot) {
        if (snapshot == null) return "UNKNOWN";
        long staleAfter = "tunnel-client".equals(snapshot.componentId) ? 24L * 60L * 60L * 1000L : 120_000L;
        if (System.currentTimeMillis() - snapshot.checkedAtEpochMillis > staleAfter) return "STALE";
        return snapshot.status.name();
    }

    private void refreshAll() {
        refreshRuntimeControls();
        refreshRegistry();
        refreshEventLog();
        if (autoRecoverySwitch != null) autoRecoverySwitch.setChecked(currentController().isAutoRecoveryEnabled());
    }

    private void refreshRegistry() {
        if (page == null || eventStore == null) return;
        Map<String, RuntimeSnapshot> snapshots = new HashMap<>();
        for (RuntimeSnapshot snapshot : eventStore.snapshots()) snapshots.put(snapshot.componentId, snapshot);
        for (ComponentSpec item : registry.all()) {
            TextView view = liveStatusViews.get(item.id);
            if (view == null) continue;
            RuntimeSnapshot snapshot = snapshots.get(item.id);
            if (snapshot == null) {
                view.setText("LIVE: НЕ ПРОВЕРЕНО • Историческое свидетельство: " + evidenceLabel(item.evidence));
                view.setTextColor(MUTED);
            } else {
                view.setText(liveStatusLabel(snapshot));
                view.setTextColor(snapshot.status == ComponentStatus.READY || snapshot.status == ComponentStatus.RUNNING
                        ? GREEN : snapshot.status == ComponentStatus.ERROR || snapshot.status == ComponentStatus.BLOCKED
                        ? AMBER : MUTED);
            }
        }
    }

    private String liveStatusLabel(RuntimeSnapshot snapshot) {
        long age = Math.max(0, System.currentTimeMillis() - snapshot.checkedAtEpochMillis);
        long staleAfter = "tunnel-client".equals(snapshot.componentId) ? 24L * 60L * 60L * 1000L
                : isRuntimeProfile(snapshot.componentId) || "buddy-mcp".equals(snapshot.componentId)
                || "jiti-monitor-service".equals(snapshot.componentId) ? 120_000L : 600_000L;
        boolean stale = age > staleAfter;
        String detail = snapshot.detail == null ? "" : snapshot.detail;
        if (detail.length() > 100) detail = detail.substring(0, 100) + "…";
        return "LIVE: " + statusLabel(snapshot.status) + " • "
                + new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(snapshot.checkedAtEpochMillis))
                + (stale ? " • УСТАРЕЛО" : "")
                + (snapshot.errorCount > 0 ? " • errors=" + snapshot.errorCount : "")
                + (snapshot.retryCount > 0 ? " • retries=" + snapshot.retryCount : "")
                + (detail.isEmpty() ? "" : " • " + detail);
    }

    private String statusLabel(ComponentStatus status) {
        switch (status) {
            case CHECKING: return "ПРОВЕРКА";
            case AVAILABLE: return "ДОСТУПЕН";
            case PID_PRESENT: return "PID ЕСТЬ, IDENTITY НЕ ПРОВЕРЕН";
            case RUNNING: return "РАБОТАЕТ";
            case READY: return "ГОТОВ";
            case STARTING: return "ЗАПУСК";
            case STOPPED: return "ОСТАНОВЛЕН";
            case NOT_READY: return "НЕ ГОТОВ";
            case ERROR: return "ОШИБКА";
            case UNAVAILABLE: return "НЕДОСТУПЕН";
            case BLOCKED: return "ЗАБЛОКИРОВАН";
            default: return "НЕ ПРОВЕРЕНО";
        }
    }

    private String evidenceLabel(EvidenceStatus value) {
        switch (value) {
            case CONFIRMED_WORKING: return "ИСТОРИЧЕСКИ РАБОТАЛО";
            case PRESENT_CONFIGURED: return "НАСТРОЕНО";
            case OBSERVED_STOPPED: return "НАБЛЮДАЛОСЬ ОСТАНОВЛЕННЫМ";
            default: return "НЕ ПРОВЕРЕНО";
        }
    }

    private void addComponentCard(ComponentSpec item) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(13), dp(12), dp(13), dp(12));
        card.setBackgroundColor(CARD);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = text(item.title, 14, FG, true);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(text(evidenceLabel(item.evidence), 10, evidenceColor(item.evidence), true));
        card.addView(row);
        TextView live = text("LIVE: НЕ ПРОВЕРЕНО", 10, MUTED, false);
        liveStatusViews.put(item.id, live);
        addTop(card, live, 3);
        addTop(card, text(item.detail, 12, MUTED, false), 5);
        if (!item.dependencies.isEmpty()) {
            addTop(card, text("Зависимости: " + String.join(", ", item.dependencies), 10, MUTED, false), 4);
        }
        LinearLayout actions = new LinearLayout(this);
        Button inspect = button("Live-проверка");
        inspect.setOnClickListener(v -> checkComponent(item.id));
        Button restart = button("Перезапустить");
        restart.setEnabled(isRuntimeProfile(item.id));
        restart.setOnClickListener(v -> confirmRestartComponent(item));
        actions.addView(inspect, new LinearLayout.LayoutParams(0, dp(40), 1f));
        actions.addView(restart, new LinearLayout.LayoutParams(0, dp(40), 1f));
        addTop(card, actions, 8);
        addCard(page, card, 7);
    }

    private int evidenceColor(EvidenceStatus value) {
        if (value == EvidenceStatus.CONFIRMED_WORKING) return GREEN;
        if (value == EvidenceStatus.OBSERVED_STOPPED) return AMBER;
        return MUTED;
    }

    private String buildEventLog() {
        if (eventStore == null) return "Журнал пока пуст.";
        java.util.List<DiagnosticEvent> events = eventStore.recent(20);
        if (events.isEmpty()) return "Журнал пока пуст. Ошибки: 0 • блокировки: 0.";
        StringBuilder value = new StringBuilder("Ошибки: ")
                .append(eventStore.countType("ERROR") + eventStore.countType("PROBE_FAILED"))
                .append(" • NOT_READY: ").append(eventStore.countType("NOT_READY"))
                .append(" • блокировки: ").append(eventStore.countType("BLOCKED"))
                .append(" • автозапуск: ").append(currentController().isAutoRecoveryEnabled() ? "включён" : "отключён")
                .append("\n\n");
        SimpleDateFormat format = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        for (DiagnosticEvent event : events) {
            value.append(format.format(new Date(event.timestampEpochMillis)))
                    .append("  ").append(event.componentId).append(" / ")
                    .append(event.eventType).append("  ")
                    .append(SecretRedactor.redact(event.message)).append('\n');
        }
        return value.toString();
    }

    private void refreshEventLog() {
        if (eventLogView != null) eventLogView.setText(buildEventLog());
    }

    private void log(String component, String type, String message) {
        if (eventStore == null) return;
        try { eventStore.append(new DiagnosticEvent(System.currentTimeMillis(), component, type, message)); }
        catch (Exception ignored) { }
    }

    private void addSection(LinearLayout parent, String label) {
        addTop(parent, text(label, 17, FG, true), 18);
    }

    private void addCard(LinearLayout parent, View child, int top) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        card.setBackgroundColor(CARD);
        card.addView(child, matchWrap());
        addTop(parent, card, top);
    }

    private void addTop(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(null, android.graphics.Typeface.BOLD);
        return view;
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setText(label);
        return button;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
