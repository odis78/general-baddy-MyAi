package app.buddy.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class UpgradePersistenceTest {
    private static final String MODE_ARGUMENT = "mode";
    private static final String PREFS_NAME = "ci_upgrade_persistence";
    private static final String PREF_MARKER = "marker";
    private static final String PREF_VALUE = "buddy-2.7.28-to-2.7.29-data-preserved";
    private static final String SECRET_NAME = "ci_upgrade_keystore_probe";
    private static final String SECRET_VALUE = "ci-only-keystore-persistence-probe";

    @Test
    public void preservesSharedPreferencesAndAndroidKeystoreAcrossPackageUpdate() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String mode = InstrumentationRegistry.getArguments().getString(MODE_ARGUMENT, "verify");
        SharedPreferences preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        if ("write".equals(mode)) {
            assertFalse("Refusing to overwrite an existing CI upgrade marker", preferences.contains(PREF_MARKER));
            assertFalse("Refusing to overwrite an existing CI Keystore marker", Secrets.has(context, SECRET_NAME));
            assertEquals(true, preferences.edit().putString(PREF_MARKER, PREF_VALUE).commit());
            Secrets.put(context, SECRET_NAME, SECRET_VALUE);
            assertTrue("Encrypted secret did not flush to disk",
                    context.getSharedPreferences("secrets", Context.MODE_PRIVATE).edit()
                            .putString("ci_upgrade_flush", "1").commit());
            assertEquals(PREF_VALUE, preferences.getString(PREF_MARKER, null));
            assertEquals(SECRET_VALUE, Secrets.get(context, SECRET_NAME));
            assertNotNull("Android Keystore marker was not created", Secrets.get(context, SECRET_NAME));
            return;
        }

        if (!"verify".equals(mode)) {
            throw new IllegalArgumentException("Unsupported upgrade persistence mode: " + mode);
        }

        assertEquals("SharedPreferences data did not survive the package update",
                PREF_VALUE, preferences.getString(PREF_MARKER, null));
        assertEquals("Android Keystore-encrypted secret did not survive the package update",
                SECRET_VALUE, Secrets.get(context, SECRET_NAME));

        preferences.edit().clear().commit();
        Secrets.remove(context, SECRET_NAME);
        context.getSharedPreferences("secrets", Context.MODE_PRIVATE).edit()
                .remove("ci_upgrade_flush").commit();
    }
}
