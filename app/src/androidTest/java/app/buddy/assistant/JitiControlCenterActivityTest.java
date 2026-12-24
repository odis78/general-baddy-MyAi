package app.buddy.assistant;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Button;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.core.app.ActivityScenario;

import org.junit.Test;

import java.util.Arrays;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class JitiControlCenterActivityTest {
    @Test
    public void unifiedStartupKeepsBridgeBeforeDroidMcp() {
        assertEquals(Arrays.asList("rea-bridge", "droidmcp"),
                JitiRuntimeController.unifiedHelperLaunchOrder());
    }

    @Test
    public void rendersCoreControlCenterSectionsAndActions() {
        try (ActivityScenario<JitiControlCenterActivity> scenario =
                     ActivityScenario.launch(JitiControlCenterActivity.class)) {
            scenario.onActivity(activity -> {
                String visibleTreeText = collectText(activity.getWindow().getDecorView());
                assertContains(visibleTreeText, "JITI CONTROL CENTER");
                assertContains(visibleTreeText, "Управление системой");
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
