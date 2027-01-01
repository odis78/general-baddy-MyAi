package app.buddy.assistant;

import static org.junit.Assert.assertTrue;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Button;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.core.app.ActivityScenario;

import org.junit.Test;

import org.junit.runner.RunWith;

import app.jiti.controlcenter.core.DiagnosticEvent;
import app.jiti.controlcenter.storage.EventStore;

@RunWith(AndroidJUnit4.class)
public final class JitiControlCenterActivityTest {
    @Test
    public void rendersCoreControlCenterSectionsAndActions() {
        try (ActivityScenario<JitiControlCenterActivity> scenario =
                     ActivityScenario.launch(JitiControlCenterActivity.class)) {
            scenario.onActivity(activity -> {
                String visibleTreeText = collectText(activity.getWindow().getDecorView());
                assertContains(visibleTreeText, "JITI CONTROL CENTER");
                assertContains(visibleTreeText, "Управление системой");
                assertContains(visibleTreeText, "Ход единого запуска");
                assertContains(visibleTreeText, "Единый запуск ещё не выполнялся.");
                assertContains(visibleTreeText, "Проверить всё");
                assertContains(visibleTreeText, "Единый запуск всего контура");
                assertContains(visibleTreeText, "Перезапустить всё");
                assertContains(visibleTreeText, "Остановить всё");
                assertContains(visibleTreeText, "Запустить Buddy");
                assertContains(visibleTreeText, "Остановить Buddy");
                assertContains(visibleTreeText, "Перезапустить Buddy");
                assertContains(visibleTreeText, "Настроить Control Plane API Key");
                assertContains(visibleTreeText, "Реестр компонентов");
                assertContains(visibleTreeText, "Каталог MCP-функций");
                assertContains(visibleTreeText, "Диагностика");
                assertContains(visibleTreeText, "Журнал событий");
                assertContains(visibleTreeText, "Запустить мониторинг");
                assertContains(visibleTreeText, "Остановить мониторинг");
                Button unifiedLaunch = findButton(activity.getWindow().getDecorView(), "Единый запуск всего контура");
                assertTrue("Unified startup must remain available before runtime snapshots exist",
                        unifiedLaunch != null && unifiedLaunch.isEnabled());
            });
        }
    }

    @Test
    public void staleBeginIsNotRenderedAsRunningAndTerminalFreezesStageTimer() {
        try (ActivityScenario<JitiControlCenterActivity> scenario =
                     ActivityScenario.launch(JitiControlCenterActivity.class)) {
            scenario.onActivity(activity -> {
                EventStore store = null;
                try {
                    java.lang.reflect.Field storeField = JitiControlCenterActivity.class
                            .getDeclaredField("eventStore");
                    storeField.setAccessible(true);
                    store = (EventStore) storeField.get(activity);
                    long now = System.currentTimeMillis();
                    store.append(new DiagnosticEvent(now - 300_000L, "system",
                            "START_SEQUENCE_BEGIN", "d01-test-stale-begin"));
                    store.append(new DiagnosticEvent(now - 299_000L, "buddy-tunnel",
                            "START_STAGE", "d01-test-old-stage"));

                    java.lang.reflect.Method refresh = JitiControlCenterActivity.class
                            .getDeclaredMethod("refreshLaunchProgress");
                    refresh.setAccessible(true);
                    refresh.invoke(activity);
                    java.lang.reflect.Field progressField = JitiControlCenterActivity.class
                            .getDeclaredField("launchProgressView");
                    progressField.setAccessible(true);
                    TextView progress = (TextView) progressField.get(activity);
                    String stale = progress.getText().toString();
                    assertContains(stale, "СТАТУС НЕ ПОДТВЕРЖДЁН");
                    assertTrue(!stale.contains("ВЫПОЛНЯЕТСЯ"));
                    assertTrue(!stale.contains("Ожидание этапа:"));

                    store.append(new DiagnosticEvent(now - 298_000L, "system",
                            "START_SEQUENCE_FINISHED", "d01-test-completed"));
                    refresh.invoke(activity);
                    String completed = progress.getText().toString();
                    assertContains(completed, "ЗАВЕРШЁН");
                    assertTrue(!completed.contains("Ожидание этапа:"));
                } catch (Exception error) {
                    throw new AssertionError("Unable to verify truthful launch progress projection", error);
                } finally {
                    if (store != null) {
                        store.getWritableDatabase().delete("events", "message LIKE ?",
                                new String[]{"d01-test-%"});
                    }
                }
            });
        }
    }

    @Test
    public void terminalStopRemainsAvailableWhileUnifiedStartIsInFlight() {
        try (ActivityScenario<JitiControlCenterActivity> scenario =
                     ActivityScenario.launch(JitiControlCenterActivity.class)) {
            scenario.onActivity(activity -> {
                try {
                    java.lang.reflect.Field inFlight = JitiControlCenterActivity.class
                            .getDeclaredField("buddyOperationInFlight");
                    inFlight.setAccessible(true);
                    inFlight.setBoolean(activity, true);
                    java.lang.reflect.Field activeAction = JitiControlCenterActivity.class
                            .getDeclaredField("activeControllerAction");
                    activeAction.setAccessible(true);
                    activeAction.set(activity, "start");
                    java.lang.reflect.Method refresh = JitiControlCenterActivity.class
                            .getDeclaredMethod("refreshRuntimeControls");
                    refresh.setAccessible(true);
                    refresh.invoke(activity);

                    Button stopAll = findButton(activity.getWindow().getDecorView(), "Остановить всё");
                    assertTrue("Terminal Stop must remain available to cancel unified startup",
                            stopAll != null && stopAll.isEnabled());
                    Button stopBuddy = findButton(activity.getWindow().getDecorView(), "Остановить Buddy");
                    assertTrue("Profile-specific Stop must not be enabled by unified-stop preemption",
                            stopBuddy == null || !stopBuddy.isEnabled());
                } catch (Exception error) {
                    throw new AssertionError("Unable to verify stop preemption UI state", error);
                }
            });
        }
    }

    @Test
    public void supersededControllerCallbacksCannotRemainCurrent() {
        assertTrue(JitiControlCenterActivity.isCurrentControllerAction(7L, 7L));
        assertTrue(!JitiControlCenterActivity.isCurrentControllerAction(6L, 7L));
        assertTrue(JitiControlCenterActivity.shouldAllowStopPreemption(true, "start"));
        assertTrue(JitiControlCenterActivity.shouldAllowStopPreemption(true, "restart"));
        assertTrue(JitiControlCenterActivity.shouldAllowStopPreemption(true, "droidmcp restart"));
        assertTrue(JitiControlCenterActivity.shouldAllowStopPreemption(true, "rea-bridge restart"));
        assertTrue(!JitiControlCenterActivity.shouldAllowStopPreemption(true, "stop"));
        assertTrue(!JitiControlCenterActivity.shouldAllowStopPreemption(false, "start"));
    }

    private static Button findButton(View view, String label) {
        if (view instanceof Button) {
            CharSequence text = ((Button) view).getText();
            if (text != null && label.contentEquals(text)) return (Button) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = findButton(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static String collectText(View view) {
        StringBuilder text = new StringBuilder();
        collectText(view, text);
        return text.toString();
    }

    private static void collectText(View view, StringBuilder out) {
        if (view instanceof TextView) {
            CharSequence value = ((TextView) view).getText();
            if (value != null) out.append(value).append('\n');
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collectText(group.getChildAt(i), out);
        }
    }

    private static void assertContains(String actual, String expected) {
        assertTrue("Missing Control Center element: " + expected, actual.contains(expected));
    }
}
