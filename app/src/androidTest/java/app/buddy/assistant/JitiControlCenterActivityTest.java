package app.buddy.assistant;

import static org.junit.Assert.assertTrue;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.core.app.ActivityScenario;

import org.junit.Test;
import org.junit.runner.RunWith;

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
                assertContains(visibleTreeText, "Проверить всё");
                assertContains(visibleTreeText, "Запустить всю инфраструктуру");
                assertContains(visibleTreeText, "Единый автоматический сценарий");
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
            });
        }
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
