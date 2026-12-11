package app.buddy.assistant;

import android.os.Bundle;
import android.app.AlertDialog;
import android.os.Environment;
import android.provider.Settings;
import android.net.Uri;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Switch;

import java.io.File;
import java.io.FileReader;
import java.io.BufferedReader;
import java.io.FileInputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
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

/** JITI Control Center embedded as a Buddy screen. This first adapter is read-only by design. */
public final class JitiControlCenterActivity extends Screen {
    private static final int BG = 0xFF10151D;
    private static final int CARD = 0xFF1B2430;
    private static final int FG = 0xFFF1F5F9;
    private static final int MUTED = 0xFF9AA8B8;
    private static final int AMBER = 0xFFFFC46B;
    private static final int GREEN = 0xFF7DD3A7;

    private final ComponentRegistry registry = app.jiti.controlcenter.core.EmbeddedBuddyRegistry.create();
    private EventStore store;
    private LinearLayout page;
    private TextView summary;
    private TextView diagnostics;
    private Button checkButton;
    private Button startButton;
    private Button restartButton;
    private Button stopButton;
    private Switch autoRecoverySwitch;
    private Button storageAccessButton;
    private final Map<String, TextView> liveViews = new HashMap<>();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = new EventStore(this);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        if (store != null && page != null) {
            refreshRegistry();
            updateControlAvailability();
            if (storageAccessButton != null) {
                storageAccessButton.setVisibility(Environment.isExternalStorageManager() ? View.GONE : View.VISIBLE);
            }
            JitiRuntimeController controller = currentController();
            if (controller != null && autoRecoverySwitch != null) {
                autoRecoverySwitch.setChecked(controller.isAutoRecoveryEnabled());
            }
        }
    }

    private void render() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(22), dp(18), dp(28));
        scroll.addView(page);

        page.addView(text("JITI CONTROL CENTER", 22, FG, true));
        addTop(page, text("Встроенный реестр инфраструктуры • 0.2.1-alpha", 13, MUTED, false), 5);
        addCard(page, text("Управление встроено в Buddy. Для работы с Android используется существующая служба специальных возможностей Buddy. Отдельная служба Accessibility и Termux RUN_COMMAND не используются.", 13, AMBER, true), 12);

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
        restartButton.setOnClickListener(v -> restartAll());
        controls.addView(restartButton, matchWrap());
        stopButton = button("Остановить всё");
        stopButton.setOnClickListener(v -> stopAll());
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
        summary = text("Команды выполняются единым контроллером внутри BuddyService. Запуск доступен только при активной службе Buddy.", 12, MUTED, false);
        addCard(page, controls, 8);
        addTop(page, summary, 8);
        updateControlAvailability();

        addSection(page, "Внутренний runtime Buddy");
        Button key = button("Настроить Control Plane API Key");
        key.setOnClickListener(v -> startActivity(new Intent(this, ControlPlaneKeyActivity.class)));
        addCard(page, key, 8);
        storageAccessButton = button("Разрешить доступ ко всем файлам для DroidMCP");
        storageAccessButton.setOnClickListener(v -> openAllFilesSettings());
        storageAccessButton.setVisibility(Environment.isExternalStorageManager() ? View.GONE : View.VISIBLE);
        addCard(page, storageAccessButton, 8);
        addTop(page, text("Это отдельное разрешение Android для чтения файлов. Спецвозможности Buddy его не заменяют. Доступ используется только read-only DroidMCP.", 12, MUTED, false), 6);

        diagnostics = text("Проверка ещё не запускалась.", 12, MUTED, false);
        addSection(page, "Диагностика");
        addCard(page, diagnostics, 8);

        addSection(page, "Реестр компонентов (" + registry.all().size() + ")");
        String category = "";
        for (ComponentSpec item : registry.all()) {
            if (!item.category.equals(category)) {
                category = item.category;
                addTop(page, text(category.toUpperCase(java.util.Locale.ROOT), 11, MUTED, true), 14);
            }
            addComponentCard(item);
        }

        addSection(page, "Каталог MCP-функций (" + ToolCatalog.baseCount()
                + " базовых + " + ToolCatalog.optionalCount() + " браузерных)");
        addCard(page, text("Каталог отражает исходный контракт JITI. Базовые и дополнительные функции показаны отдельно; наличие записи в каталоге само по себе не доказывает, что инструмент опубликован текущим Buddy MCP.", 12, MUTED, false), 8);
        String currentToolGroup = "";
        StringBuilder toolNames = new StringBuilder();
        for (ToolSpec tool : ToolCatalog.all()) {
            if (!tool.group.equals(currentToolGroup)) {
                if (toolNames.length() > 0) addCard(page, text(toolNames.toString(), 12, FG, false), 6);
                currentToolGroup = tool.group;
                toolNames = new StringBuilder(currentToolGroup).append(":\\n");
            }
            if (toolNames.charAt(toolNames.length() - 1) != '\\n') toolNames.append(", ");
            toolNames.append(tool.name);
            if (tool.risk == ToolSpec.Risk.PRIVILEGED) toolNames.append(" [PRIVILEGED]");
            else if (tool.risk == ToolSpec.Risk.SENSITIVE_READ) toolNames.append(" [SENSITIVE]");
        }
        if (toolNames.length() > 0) addCard(page, text(toolNames.toString(), 12, FG, false), 6);

        addSection(page, "Журнал событий");
        addCard(page, text(buildEventLog(), 11, MUTED, false), 8);
        setContentView(scroll);
    }

    private void checkAll() {
        JitiRuntimeController controller = currentController();
        if (controller != null) {
            checkButton.setEnabled(false);
            controller.checkAll(new JitiRuntimeController.Listener() {
                @Override public void onProgress(String message) {
                    runOnUiThread(() -> diagnostics.setText(message));
                }
                @Override public void onFinished(boolean allReady) {
                    runOnUiThread(() -> {
                        diagnostics.setText(allReady ? "Все три профиля прошли полную проверку." :
                                "Проверка завершена. Смотри состояния и журнал ниже.");
                        checkButton.setEnabled(true);
                        refreshRegistry();
                    });
                }
            });
            return;
        }
        runReadOnlyLocalDiagnostics();
    }

    private void startAll() {
        runControllerAction("start", (controller, listener) -> controller.startAll(listener));
    }

    private void restartAll() {
        new AlertDialog.Builder(this)
                .setTitle("Перезапустить компоненты?")
                .setMessage("Buddy сначала остановит принадлежащие ему процессы. Если хотя бы один процесс не завершится после SIGTERM или его идентичность нельзя будет подтвердить, запуск новой последовательности будет отменён.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Перезапустить", (dialog, which) ->
                        runControllerAction("restart", (controller, listener) ->
                                controller.restartAll(listener, true)))
                .show();
    }

    private void stopAll() {
        new AlertDialog.Builder(this)
                .setTitle("Остановить компоненты?")
                .setMessage("Будут остановлены только процессы с подтверждённой идентичностью, принадлежащие Buddy. Используется SIGTERM. Если процесс не завершится, он останется отмеченным как ошибка, без принудительного SIGKILL.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Остановить", (dialog, which) ->
                        runControllerAction("stop", (controller, listener) ->
                                controller.stopAll(listener, true)))
                .show();
    }

    private interface ControllerAction {
        void run(JitiRuntimeController controller, JitiRuntimeController.Listener listener);
    }

    private void runControllerAction(String action, ControllerAction operation) {
        JitiRuntimeController controller = currentController();
        if (controller == null) {
            summary.setText("Buddy AccessibilityService не подключён. Сначала включи существующую службу Buddy.");
            return;
        }
        setActionButtons(false);
        diagnostics.setText("Выполняется: " + action);
        operation.run(controller, new JitiRuntimeController.Listener() {
            @Override public void onProgress(String message) {
                runOnUiThread(() -> diagnostics.setText(message));
            }
            @Override public void onFinished(boolean allReady) {
                runOnUiThread(() -> {
                    if ("stop".equals(action)) {
                        diagnostics.setText(allReady ? "Все принадлежащие Buddy процессы остановлены безопасно."
                                : "Остановка завершена не полностью. Неподтверждённые PID сохранены без сигналов.");
                    } else {
                        diagnostics.setText(action + (allReady ? ": все профили готовы." :
                                ": завершено частично или с ошибками. Проверь журнал."));
                    }
                    setActionButtons(true);
                    refreshRegistry();
                });
            }
        });
    }

    private JitiRuntimeController currentController() {
        BuddyService service = BuddyService.get();
        return service == null ? null : service.jitiRuntimeController();
    }

    private void openAllFilesSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception unavailable) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
            catch (Exception ignored) {
                diagnostics.setText("Android не открыл экран разрешения доступа ко всем файлам.");
            }
        }
    }

    private void updateControlAvailability() {
        boolean enabled = currentController() != null;
        if (startButton != null) startButton.setEnabled(enabled);
        if (restartButton != null) restartButton.setEnabled(enabled);
        if (stopButton != null) stopButton.setEnabled(enabled);
        if (autoRecoverySwitch != null) autoRecoverySwitch.setEnabled(enabled);
    }

    private void setActionButtons(boolean enabled) {
        boolean serviceReady = currentController() != null;
        if (checkButton != null) checkButton.setEnabled(enabled);
        if (startButton != null) startButton.setEnabled(enabled && serviceReady);
        if (restartButton != null) restartButton.setEnabled(enabled && serviceReady);
        if (stopButton != null) stopButton.setEnabled(serviceReady);
    }

    private void runReadOnlyLocalDiagnostics() {
        checkButton.setEnabled(false);
        diagnostics.setText("Выполняются read-only проверки локальных сервисов, процессов, динамических health URL и MCP-каталогов…");
        new Thread(() -> {
            StringBuilder report = new StringBuilder();
            long now = System.currentTimeMillis();
            boolean linux = Linux.installed(this);
            save("buddy-linux", linux ? ComponentStatus.AVAILABLE : ComponentStatus.UNAVAILABLE,
                    0, linux ? "Buddy Alpine/PRoot установлен" : "Buddy Linux ещё не установлен", now);
            boolean access = BuddyService.get() != null;
            save("buddy-accessibility", access ? ComponentStatus.RUNNING : ComponentStatus.UNAVAILABLE,
                    0, access ? "BuddyService подключён" : "BuddyService не подключён", now);
            boolean mcp = RuntimeHealthProbe.isBuddyMcpAvailable(this);
            save("buddy-mcp", mcp ? ComponentStatus.READY : ComponentStatus.NOT_READY,
                    0, "Authenticated local MCP probe on 127.0.0.1:" + McpServer.PORT, now);
            report.append("Buddy Accessibility: ").append(access ? "RUNNING" : "NOT CONNECTED").append('\n');
            report.append("Buddy MCP 8766: ").append(mcp ? "READY" : "NOT READY").append('\n');
            report.append("Compatibility port 8765: ").append(RuntimeHealthProbe.isLoopbackPortOpen(8765) ? "OPEN" : "CLOSED").append('\n');
            report.append("Buddy Linux: ").append(linux ? "INSTALLED" : "NOT INSTALLED").append('\n');
            boolean keyReady = Secrets.has(this, "tunnel_control_plane_api_key")
                    && Secrets.get(this, "tunnel_control_plane_api_key") != null;
            save("control-plane-key", keyReady ? ComponentStatus.AVAILABLE : ComponentStatus.BLOCKED,
                    0, keyReady ? "Encrypted credential is readable from Android Keystore" : "Control Plane key is not available", now);
            report.append("Control Plane API Key: ").append(keyReady ? "STORED" : "MISSING").append('\n');
            runOnUiThread(() -> {
                diagnostics.setText(report.toString());
                summary.setText("Read-only диагностика завершена. Полное управление доступно после подключения BuddyService.");
                checkButton.setEnabled(true);
                refreshRegistry();
            });
        }, "jiti-readonly-diagnostics").start();
    }

    private void checkProfile(String componentId, String directory, String configName,
                              int expectedTools, StringBuilder report, long now) {
        File runtimeDir = new File(getFilesDir(), "runtime/" + directory);
        File config = new File(runtimeDir, configName);
        File pidFile = new File(runtimeDir, "buddy-supervisor.pid");
        File healthFile = new File(runtimeDir, "health.url");
        int pid = readPid(pidFile);
        ComponentStatus status;
        String detail;
        if (!runtimeDir.isDirectory() || !config.isFile()) {
            status = ComponentStatus.UNAVAILABLE;
            detail = "Внутренний профиль ещё не установлен";
        } else if (pid <= 0) {
            status = ComponentStatus.STOPPED;
            detail = "PID отсутствует; процесс не считается запущенным";
        } else if (!matchesProcess(pid, config)) {
            status = ComponentStatus.BLOCKED;
            detail = "PID найден, но идентичность процесса не подтверждена";
        } else if (!RuntimeHealthProbe.isReady(healthFile)) {
            status = ComponentStatus.RUNNING;
            detail = "Процесс идентифицирован; динамический health endpoint не готов";
        } else if (!RuntimeHealthProbe.isMcpDiscovered(healthFile, expectedTools)) {
            status = ComponentStatus.NOT_READY;
            detail = "Health доступен, но MCP discovery не подтвердил ожидаемый каталог";
        } else if (!RuntimeHealthProbe.isRemoteConnected(healthFile, expectedTools)) {
            status = ComponentStatus.NOT_READY;
            detail = "Process, health and MCP discovery passed; accepted remote delivery/control-plane polling is not confirmed";
        } else {
            status = ComponentStatus.READY;
            detail = SecretRedactor.redact(RuntimeHealthProbe.diagnostics(healthFile));
        }
        save(componentId, status, pid, detail, now);
        if (report != null) report.append(componentId).append(": ").append(status.name())
                .append(" · ").append(SecretRedactor.redact(detail)).append('\n');
    }

    private boolean matchesProcess(int pid, File config) {
        File cmdline = new File("/proc/" + pid + "/cmdline");
        if (!cmdline.isFile()) return false;
        try (FileInputStream in = new FileInputStream(cmdline)) {
            byte[] data = new byte[8192];
            int n = in.read(data);
            if (n <= 0) return false;
            String value = new String(data, 0, n, StandardCharsets.UTF_8);
            return value.contains("libtunnel-client.so")
                    && value.contains(config.getAbsolutePath());
        } catch (Exception ignored) {
            return false;
        }
    }

    private int readPid(File file) {
        if (!file.isFile()) return 0;
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line = reader.readLine();
            int pid = line == null ? 0 : Integer.parseInt(line.trim());
            return pid > 0 ? pid : 0;
        } catch (Exception ignored) {
            return 0;
        }
    }

    private void save(String id, ComponentStatus status, int pid, String detail, long now) {
        store.saveSnapshot(new RuntimeSnapshot(id, status, now, pid, 0, 0, detail));
        store.append(new DiagnosticEvent(now, id, "READ_ONLY_CHECK", status.name() + ": " + detail));
    }

    private void refreshRegistry() {
        if (page == null) return;
        for (ComponentSpec item : registry.all()) {
            TextView view = liveViews.get(item.id);
            if (view == null) continue;
            RuntimeSnapshot snapshot = store.snapshot(item.id);
            if (snapshot == null) {
                view.setText("Состояние: не проверено в этой установке · Историческое свидетельство: " + evidence(item.evidence));
                view.setTextColor(MUTED);
            } else {
                view.setText("Состояние: " + snapshot.status.name() + " · " + snapshot.detail);
                view.setTextColor(snapshot.status == ComponentStatus.READY || snapshot.status == ComponentStatus.RUNNING
                        ? GREEN : snapshot.status == ComponentStatus.ERROR || snapshot.status == ComponentStatus.BLOCKED
                        ? AMBER : MUTED);
            }
        }
    }

    private String buildEventLog() {
        StringBuilder out = new StringBuilder();
        for (DiagnosticEvent event : store.recent(20)) {
            out.append(new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT)
                    .format(new java.util.Date(event.timestampEpochMillis)))
                    .append(" · ").append(event.componentId).append(" · ")
                    .append(event.eventType).append(" · ").append(event.message).append('\n');
        }
        return out.length() == 0 ? "Событий пока нет." : out.toString();
    }

    private void addComponentCard(ComponentSpec item) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackgroundColor(CARD);
        card.addView(text(item.title, 14, FG, true));
        addTop(card, text(item.detail, 11, MUTED, false), 3);
        TextView state = text("", 11, MUTED, false);
        addTop(card, state, 5);
        liveViews.put(item.id, state);
        addTop(page, card, 6);
    }

    private String evidence(EvidenceStatus value) {
        switch (value) {
            case CONFIRMED_WORKING: return "подтверждено в историческом checkpoint";
            case PRESENT_CONFIGURED: return "было установлено/настроено";
            case OBSERVED_STOPPED: return "наблюдалось остановленным";
            default: return "не проверено";
        }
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
