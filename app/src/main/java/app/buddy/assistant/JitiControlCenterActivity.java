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
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.List;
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
    private final Map<String, Button> profileRestartButtons = new HashMap<>();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private EventStore eventStore;
    private LinearLayout page;
    private TextView summary;
    private TextView launchProgressView;
    private TextView runtimeStatusView;
    private TextView buddyControlStatusView;
    private TextView diagnostics;
    private TextView eventLogView;
    private Button runtimeCheckButton;
    private Button exportReportButton;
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
    private long controllerActionGeneration;
    private String activeControllerAction;

    private final Runnable refreshRunnable = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            refreshEventLog();
            refreshRuntimeControls();
            refreshRegistry();
            refreshLaunchProgress();
            uiHandler.postDelayed(this, buddyOperationInFlight ? 1_000L : UI_REFRESH_MS);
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
        startButton = button("Единый запуск всего контура");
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
            if (controller != null) {
                controller.setAutoRecovery(checked);
                if (checked && !MonitorService.running) requestNotificationAndStart();
            }
        });
        addTop(controls, autoRecoverySwitch, 10);
        addCard(page, controls, 8);
        summary = text("Контроллер JITI принадлежит процессу Buddy, а не циклу подключения AccessibilityService.", 12, MUTED, false);
        addCard(page, summary, 8);

        addSection(page, "Ход единого запуска");
        launchProgressView = text("Единый запуск ещё не выполнялся.", 12, MUTED, false);
        addCard(page, launchProgressView, 8);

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
        exportReportButton = button("Экспортировать полный диагностический отчёт");
        exportReportButton.setOnClickListener(v -> exportDiagnosticReport());
        addCard(page, exportReportButton, 8);

        addSection(page, "Журнал событий");
        eventLogView = text(buildEventLog(), 11, MUTED, false);
        addCard(page, eventLogView, 8);
        setContentView(scroll);
        refreshAll();
    }

    private void checkAll() {
        // The primary "check everything" action always runs the complete read-only audit,
        // not only the narrower profile state refresh.
        runRuntimeDiagnostics();
    }

    private void startAll() {
        new AlertDialog.Builder(this)
                .setTitle("Запустить инфраструктуру Buddy?")
                .setMessage("Будут подготовлены Buddy Linux/PRoot и внутренние MCP-компоненты. Затем в фиксированной последовательности запускаются Buddy main, дополнительный канал REA 6.5.0 (если он включён и готов), REA Bridge и DroidMCP. Buddy MCP и сохранённый Control Plane API Key проверяются до запуска. После последовательности автоматически запускается фоновый мониторинг, если Android разрешает уведомления.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Запустить", (dialog, which) ->
                        runControllerAction("start", (controller, listener) -> controller.startAll(listener)))
                .show();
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
        new AlertDialog.Builder(this)
                .setTitle("Запустить Buddy Tunnel Client?")
                .setMessage("Будет запущен только основной Buddy Tunnel Client. Перед запуском повторно проверяются Buddy Linux/PRoot, pinned binary, authenticated Buddy MCP, Control Plane API Key и идентичность существующего процесса. REA остаётся каналом внутри Buddy main.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Запустить", (dialog, which) ->
                        runControllerAction("Buddy Tunnel start", (controller, listener) -> controller.startBuddyTunnel(listener)))
                .show();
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
        boolean stopPreemption = "stop".equals(action) && canPreemptWithStop();
        if (buddyOperationInFlight && !stopPreemption) {
            diagnostics.setText("Операция уже выполняется. Повторная команда заблокирована.");
            return;
        }
        JitiRuntimeController controller = currentController();
        if (controller == null) {
            summary.setText("Внутренний JITI controller недоступен.");
            return;
        }
        final long actionGeneration = ++controllerActionGeneration;
        activeControllerAction = action;
        buddyOperationInFlight = true;
        setMainButtons(false);
        refreshRuntimeControls();
        diagnostics.setText("Выполняется: " + action);
        refreshLaunchProgress();
        uiHandler.removeCallbacks(refreshRunnable);
        uiHandler.postDelayed(refreshRunnable, 1_000L);
        operation.run(controller, new JitiRuntimeController.Listener() {
            @Override public void onProgress(String message) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()
                            || !isCurrentControllerAction(actionGeneration, controllerActionGeneration)) return;
                    diagnostics.setText(SecretRedactor.redact(message));
                });
            }
            @Override public void onFinished(boolean success) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()
                            || !isCurrentControllerAction(actionGeneration, controllerActionGeneration)) return;
                    diagnostics.setText(action + (success ? ": операция подтверждена." :
                            ": операция завершена не полностью. Проверь live-состояния и журнал."));
                    activeControllerAction = null;
                    buddyOperationInFlight = false;
                    setMainButtons(true);
                    refreshAll();
                    if (("start".equals(action) || "Buddy Tunnel start".equals(action))
                            && !MonitorService.running) {
                        // Start the observer after an explicit profile start so an enabled
                        // automatic-recovery policy is actually serviced in the foreground.
                        // Android notification permission is requested by the foreground Activity.
                        requestNotificationAndStart();
                    } else {
                        MonitorService.pollNow(JitiControlCenterActivity.this);
                    }
                });
            }
        });
    }


    private void exportDiagnosticReport() {
        if (exportReportButton == null || !exportReportButton.isEnabled()) return;
        final String latestDiagnostics = diagnostics == null ? "UNKNOWN" : diagnostics.getText().toString();
        final String latestRuntime = runtimeStatusView == null ? "UNKNOWN" : runtimeStatusView.getText().toString();
        final String latestSummary = summary == null ? "UNKNOWN" : summary.getText().toString();
        exportReportButton.setEnabled(false);
        new Thread(() -> {
            EventStore reportStore = new EventStore(getApplicationContext());
            String fileName = "JITI-diagnostic-" +
                    new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".txt";
            String resultMessage;
            boolean saved = false;
            try {
                Date generatedAt = new Date();
                SimpleDateFormat timestamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.ROOT);
                StringBuilder report = new StringBuilder(16_384);
                report.append("JITI CONTROL CENTER DIAGNOSTIC REPORT\n")
                        .append("Generated: ").append(timestamp.format(generatedAt)).append('\n')
                        .append("Application: ").append(getPackageName()).append('\n')
                        .append("Version: ").append(BuildInfo.VERSION).append(" (versionCode ")
                        .append(BuildInfo.VERSION_CODE).append(")\n")
                        .append("Android API: ").append(Build.VERSION.SDK_INT).append('\n')
                        .append("Collection: read-only export; no process start/stop/restart or settings changes.\n")
                        .append("PID values are included only when present in a saved snapshot; 0 means not reported.\n")
                        .append("Socket/port inventory is not inferred when the platform did not expose it.\n")
                        .append("Control Plane key material is never exported.\n\n")
                        .append("LATEST CONTROL CENTER VIEW\n")
                        .append("Runtime status:\n").append(SecretRedactor.redact(latestRuntime)).append("\n")
                        .append("Summary:\n").append(SecretRedactor.redact(latestSummary)).append("\n")
                        .append("Latest diagnostics:\n").append(SecretRedactor.redact(latestDiagnostics)).append("\n\n")
                        .append("SAVED COMPONENT SNAPSHOTS\n");
                List<RuntimeSnapshot> snapshots = reportStore.snapshots();
                report.append("Snapshot count: ").append(snapshots.size()).append("\n");
                for (RuntimeSnapshot snapshot : snapshots) {
                    report.append("\n[").append(snapshot.componentId).append("] ")
                            .append(snapshot.status.name())
                            .append(" checkedAt=").append(snapshot.checkedAtEpochMillis > 0
                                    ? timestamp.format(new Date(snapshot.checkedAtEpochMillis)) : "UNKNOWN")
                            .append(" pid=").append(snapshot.pid > 0 ? String.valueOf(snapshot.pid) : "NOT_REPORTED")
                            .append(" errors=").append(snapshot.errorCount)
                            .append(" retries=").append(snapshot.retryCount)
                            .append("\ndetail: ").append(SecretRedactor.redact(snapshot.detail)).append('\n');
                }
                report.append("\nRECENT EVENT JOURNAL\n")
                        .append("Exported recent events: up to 200; persistent journal is bounded to 2000.\n");
                List<DiagnosticEvent> events = reportStore.recent(200);
                report.append("Events included: ").append(events.size()).append("\n");
                for (DiagnosticEvent event : events) {
                    report.append(timestamp.format(new Date(event.timestampEpochMillis))).append("  ")
                            .append(SecretRedactor.redact(event.componentId)).append(" / ")
                            .append(SecretRedactor.redact(event.eventType)).append("  ")
                            .append(SecretRedactor.redact(event.message)).append('\n');
                }
                byte[] bytes = SecretRedactor.redact(report.toString()).getBytes(StandardCharsets.UTF_8);
                Uri savedUri = PhoneTools.toDownloads(getApplicationContext(),
                        new ByteArrayInputStream(bytes), fileName, null);
                if (savedUri == null) throw new IllegalStateException("Downloads provider returned no file");
                saved = true;
                resultMessage = "Отчёт сохранён: Download/Buddy/" + fileName;
            } catch (Exception ignored) {
                resultMessage = "Не удалось сохранить отчёт. Исходные данные и настройки не изменены.";
            } finally {
                reportStore.close();
            }
            final boolean completed = saved;
            final String message = resultMessage;
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    exportReportButton.setEnabled(true);
                    Toast.makeText(JitiControlCenterActivity.this, message,
                            completed ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
                }
            });
        }, "jiti-diagnostic-export").start();
    }

    private void runRuntimeDiagnostics() {
        if (diagnosticsInFlight) return;
        diagnosticsInFlight = true;
        runtimeCheckButton.setEnabled(false);
        diagnostics.setText("Выполняются фиксированные read-only операции Buddy Runtime. Для каждой сохраняются exitCode, stdout, stderr, internalError, длительность и признак усечения. Командная строка и произвольный shell недоступны.");
        new Thread(() -> {
            EventStore diagnosticStore = new EventStore(getApplicationContext());
            StringBuilder report = new StringBuilder("Buddy Runtime diagnostic session\n");
            List<BuddyRuntimeAdapter.Result> environment = BuddyRuntimeAdapter.runEnvironmentAudit(this);
            for (BuddyRuntimeAdapter.Result result : environment) {
                appendAdapterResult(report, result);
                switch (result.operation) {
                    case TUNNEL_CLIENT_VERSION:
                        saveProbeSnapshot(diagnosticStore, "tunnel-client", result.succeeded() ? ComponentStatus.AVAILABLE : ComponentStatus.UNAVAILABLE,
                                result.succeeded() ? "Pinned Tunnel Client 0.0.19 SHA-256 verified" : result.stderr);
                        break;
                    case BUDDY_ENV_SOURCE_AUDIT:
                        saveProbeSnapshot(diagnosticStore, "control-plane-key", result.succeeded() ? ComponentStatus.AVAILABLE : ComponentStatus.BLOCKED,
                                result.succeeded() ? "Encrypted Control Plane credential is readable from Android Keystore" : "Control Plane key missing or unreadable");
                        break;
                    case REA_CHANNEL_LOCAL:
                        saveProbeSnapshot(diagnosticStore, "rea-mcp", result.succeeded() ? ComponentStatus.AVAILABLE : ComponentStatus.UNAVAILABLE,
                                result.succeeded() ? "REA local 207-tool/6-prompt probe passed; remote delivery remains separate" : "REA local runtime is not ready");
                        break;
                    default:
                        break;
                }
            }

            JitiRuntimeController controller = currentController();
            if (controller == null) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    diagnostics.setText(SecretRedactor.redact(report.append("JITI controller: UNAVAILABLE").toString()));
                    diagnosticsInFlight = false;
                    runtimeCheckButton.setEnabled(true);
                    refreshAll();
                });
                diagnosticStore.close();
                return;
            }
            controller.checkAll(new JitiRuntimeController.Listener() {
                @Override public void onProgress(String message) {
                    runOnUiThread(() -> { if (isFinishing() || isDestroyed()) return; summary.setText(SecretRedactor.redact(message)); });
                }
                @Override public void onFinished(boolean allReady) {
                    List<BuddyRuntimeAdapter.Result> live = BuddyRuntimeAdapter.runLiveInventory(diagnosticStore);
                    diagnosticStore.close();
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        report.append(BuddyDiagnosticAnalyzer.analyze(environment, live));
                        report.append("\nLive controller inventory\n");
                        for (BuddyRuntimeAdapter.Result result : live) appendAdapterResult(report, result);
                        report.append("\nProfile health/MCP/remote-delivery aggregate: ")
                                .append(allReady ? "ALL READY" : "PARTIAL / NOT READY");
                        diagnostics.setText(SecretRedactor.redact(report.toString()));
                        diagnosticsInFlight = false;
                        runtimeCheckButton.setEnabled(true);
                        refreshAll();
                    });
                }
            });
        }, "jiti-runtime-diagnostics").start();
    }

    private void appendAdapterResult(StringBuilder report, BuddyRuntimeAdapter.Result result) {
        if (report.length() >= 64_000) return;
        report.append("\n#").append(result.executionId).append(" ").append(result.operation)
                .append(" exitCode=").append(result.exitCode)
                .append(" internalError=").append(result.internalError)
                .append(" durationMs=").append(result.durationMillis)
                .append(" truncated=").append(result.truncated).append('\n');
        if (!result.stdout.isEmpty()) report.append("stdout:\n").append(SecretRedactor.redact(result.stdout)).append('\n');
        if (!result.stderr.isEmpty()) report.append("stderr:\n").append(SecretRedactor.redact(result.stderr)).append('\n');
        if (!result.internalErrorMessage.isEmpty()) {
            report.append("internalErrorMessage: ").append(SecretRedactor.redact(result.internalErrorMessage)).append('\n');
        }
        if (report.length() > 64_000) report.append("\n[DIAGNOSTIC REPORT TRUNCATED]");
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

    static boolean shouldAllowStopPreemption(boolean operationInFlight, String activeAction) {
        return operationInFlight && ("start".equals(activeAction)
                || "restart".equals(activeAction)
                || "Buddy Tunnel start".equals(activeAction)
                || (activeAction != null && activeAction.endsWith(" restart")));
    }

    static boolean isCurrentControllerAction(long callbackGeneration, long currentGeneration) {
        return callbackGeneration == currentGeneration;
    }

    private boolean canPreemptWithStop() {
        return shouldAllowStopPreemption(buddyOperationInFlight, activeControllerAction);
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
        // Monitoring observes/recoveries an already-selected runtime; it must not be a
        // prerequisite for the first explicit start (otherwise Start All is unreachable
        // until a separate service has been started manually).
        // A terminal Stop remains available while a Start/Restart is running so the
        // controller can advance its cancellation epoch and interrupt the active worker.
        boolean canStop = binary && !buddyOperationInFlight;
        boolean canStopAll = canStop || canPreemptWithStop();
        boolean controlsReady = canStop;
        boolean canStart = controlsReady && linux && mcp && key;
        if (buddyStartButton != null) buddyStartButton.setEnabled(canStart);
        if (buddyStopButton != null) buddyStopButton.setEnabled(canStop);
        if (buddyRestartButton != null) buddyRestartButton.setEnabled(canStart);
        // The unified sequence owns Linux/runtime preparation and performs its own authenticated preflight.
        // Do not block first-time setup on snapshots that can only be produced by that sequence.
        if (startButton != null) startButton.setEnabled(currentController() != null && !buddyOperationInFlight);
        if (restartButton != null) restartButton.setEnabled(canStart);
        if (stopButton != null) stopButton.setEnabled(canStopAll);
        for (Button profileRestart : profileRestartButtons.values()) profileRestart.setEnabled(canStart);
        if (buddyControlStatusView != null) {
            String state = buddyOperationInFlight ? "Операция Buddy уже выполняется."
                    : !binary ? "Pinned Tunnel Client runtime не подтверждён последней SHA-256 проверкой."
                    : !linux || !mcp || !key ? "Единый запуск сам подготовит Buddy Linux и runtime. Для него необходимы authenticated Buddy MCP и сохранённый Control Plane API Key; отдельный запуск/перезапуск Buddy требует уже подтверждённый Linux. Безопасная остановка остаётся доступной."
                    : !monitor ? "Запуск профилей доступен. Мониторинг сейчас остановлен; включи его отдельно для периодических проверок и автовосстановления."
                    : "Управление Buddy Tunnel Client доступно. Каждая команда проверяет фиксированный профиль и process identity.";
            buddyControlStatusView.setText(state);
            buddyControlStatusView.setTextColor(controlsReady ? GREEN : AMBER);
        }
        if (storageAccessButton != null) storageAccessButton.setVisibility(
                Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager() ? View.GONE : View.VISIBLE);
        if (autoRecoverySwitch != null) autoRecoverySwitch.setEnabled(currentController() != null);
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
        refreshLaunchProgress();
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
        if (isRuntimeProfile(item.id)) profileRestartButtons.put(item.id, restart);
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

    private void refreshLaunchProgress() {
        if (launchProgressView == null || eventStore == null) return;
        java.util.List<DiagnosticEvent> events = eventStore.recent(2000);
        DiagnosticEvent begin = null;
        for (DiagnosticEvent event : events) {
            if ("system".equals(event.componentId) && "START_SEQUENCE_BEGIN".equals(event.eventType)) {
                begin = event;
                break;
            }
        }
        if (begin == null) {
            launchProgressView.setText("Единый запуск ещё не выполнялся.");
            launchProgressView.setTextColor(MUTED);
            return;
        }

        DiagnosticEvent currentStage = null;
        DiagnosticEvent finished = null;
        DiagnosticEvent lastFailure = null;
        for (DiagnosticEvent event : events) {
            if (event.timestampEpochMillis < begin.timestampEpochMillis) continue;
            if (currentStage == null && "START_STAGE".equals(event.eventType)) currentStage = event;
            if (finished == null && ("START_SEQUENCE_FINISHED".equals(event.eventType)
                    || "START_SEQUENCE_FAILED".equals(event.eventType)
                    || "START_SEQUENCE_CANCELLED".equals(event.eventType))) finished = event;
            if (lastFailure == null && ("ERROR".equals(event.eventType)
                    || "BLOCKED".equals(event.eventType) || "NOT_READY".equals(event.eventType)
                    || "UNAVAILABLE".equals(event.eventType) || "READINESS_TIMEOUT".equals(event.eventType)
                    || "HELPER_RUNTIME_FAILED".equals(event.eventType)
                    || "DEPENDENCY_BLOCKED".equals(event.eventType))) {
                lastFailure = event;
            }
        }

        long now = System.currentTimeMillis();
        long elapsed = Math.max(0L, now - begin.timestampEpochMillis) / 1000L;
        StringBuilder value = new StringBuilder();
        value.append(finished == null ? "ВЫПОЛНЯЕТСЯ" :
                ("START_SEQUENCE_FINISHED".equals(finished.eventType) ? "ЗАВЕРШЁН"
                        : "START_SEQUENCE_CANCELLED".equals(finished.eventType) ? "ОТМЕНЁН" : "НЕ ЗАВЕРШЁН"))
                .append(" • общее время ").append(String.format(Locale.ROOT, "%02d:%02d", elapsed / 60L, elapsed % 60L));
        if (currentStage != null) {
            value.append("\nТекущий этап: ").append(currentStage.componentId)
                    .append("\n").append(SecretRedactor.redact(currentStage.message));
            long stageSeconds = Math.max(0L, now - currentStage.timestampEpochMillis) / 1000L;
            value.append("\nОжидание этапа: ")
                    .append(String.format(Locale.ROOT, "%02d:%02d", stageSeconds / 60L, stageSeconds % 60L));
            RuntimeSnapshot snapshot = eventStore.snapshot(currentStage.componentId);
            if (snapshot != null) {
                value.append("\nСостояние: ").append(statusLabel(snapshot.status))
                        .append(" • проверено ")
                        .append(new SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                                .format(new Date(snapshot.checkedAtEpochMillis)));
                if (snapshot.pid > 0) value.append(" • PID ").append(snapshot.pid);
                if (snapshot.errorCount > 0) value.append(" • errors=").append(snapshot.errorCount);
                if (snapshot.retryCount > 0) value.append(" • retries=").append(snapshot.retryCount);
                if (snapshot.detail != null && !snapshot.detail.trim().isEmpty()) {
                    value.append("\nДоказательство: ").append(SecretRedactor.redact(snapshot.detail));
                }
            } else {
                value.append("\nСостояние: этап подготовки, отдельный процесс не запускается.");
            }
            if (isRuntimeProfile(currentStage.componentId)) {
                value.append("\nЛимит ожидания готовности профиля: 120 секунд.");
            }
        } else {
            value.append("\nЭтап запуска пока не записан.");
        }
        if (finished != null) value.append("\nРезультат: ").append(SecretRedactor.redact(finished.message));
        if (lastFailure != null) {
            value.append("\nПоследняя ошибка/блокировка: ")
                    .append(lastFailure.componentId).append(" / ").append(lastFailure.eventType)
                    .append(" • ").append(SecretRedactor.redact(lastFailure.message));
        }
        launchProgressView.setText(value.toString());
        launchProgressView.setTextColor(finished == null ? AMBER :
                ("START_SEQUENCE_FINISHED".equals(finished.eventType) ? GREEN : AMBER));
    }

    private void saveProbeSnapshot(String id, ComponentStatus status, String detail) {
        try {
            long now = System.currentTimeMillis();
            RuntimeSnapshot previous = eventStore.snapshot(id);
            int errors = status == ComponentStatus.ERROR || status == ComponentStatus.BLOCKED
                    || status == ComponentStatus.UNAVAILABLE
                    ? (previous == null ? 1 : previous.errorCount + 1) : 0;
            eventStore.saveSnapshot(new RuntimeSnapshot(id, status, now, 0, errors, 0, detail));
            log(id, status.name(), detail);
        } catch (Exception ignored) {
            // The Activity may be closing while the background diagnostic worker finishes.
        }
    }

    private void saveProbeSnapshot(EventStore target, String id, ComponentStatus status, String detail) {
        if (target == null) return;
        try {
            long now = System.currentTimeMillis();
            RuntimeSnapshot previous = target.snapshot(id);
            int errors = status == ComponentStatus.ERROR || status == ComponentStatus.BLOCKED
                    || status == ComponentStatus.UNAVAILABLE
                    ? (previous == null ? 1 : previous.errorCount + 1) : 0;
            target.saveSnapshot(new RuntimeSnapshot(id, status, now, 0, errors, 0, detail));
            target.append(new DiagnosticEvent(now, id, status.name(), SecretRedactor.redact(detail)));
        } catch (Exception ignored) { }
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
