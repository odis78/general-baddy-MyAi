package app.buddy.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class ControlPlaneKeyActivityTest {
    private static final String SECRET_NAME = "tunnel_control_plane_api_key";
    private static final String TEST_KEY = "ci-only-control-plane-key-never-for-production";

    @Test
    public void savesCredentialToKeystoreAndClearsInput() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse("Refusing to overwrite an existing Control Plane credential",
                Secrets.has(context, SECRET_NAME));
        try (ActivityScenario<ControlPlaneKeyActivity> scenario =
                     ActivityScenario.launch(ControlPlaneKeyActivity.class)) {
            scenario.onActivity(activity -> {
                EditText input = findEditText(activity.getWindow().getDecorView());
                Button save = findButton(activity.getWindow().getDecorView(),
                        activity.getString(R.string.control_plane_key_save));
                assertNotNull("Control Plane key input is missing", input);
                assertNotNull("Control Plane key save button is missing", save);

                input.setText(TEST_KEY);
                save.performClick();

                assertEquals("Secret input must be cleared after successful save", "",
                        input.getText().toString());
                assertEquals("Credential must round-trip through Android Keystore",
                        TEST_KEY, Secrets.get(activity, SECRET_NAME));
                assertTrue(collectText(activity.getWindow().getDecorView()).contains(
                        activity.getString(R.string.control_plane_key_saved_verified)));
            });
        } finally {
            Secrets.remove(context, SECRET_NAME);
        }
    }

    private static EditText findEditText(View view) {
        if (view instanceof EditText) return (EditText) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                EditText found = findEditText(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Button findButton(View view, String label) {
        if (view instanceof Button && label.contentEquals(((Button) view).getText())) return (Button) view;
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
        StringBuilder out = new StringBuilder();
        collectText(view, out);
        return out.toString();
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
}
