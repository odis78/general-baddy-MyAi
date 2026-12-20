package app.buddy.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

@RunWith(AndroidJUnit4.class)
public final class UpgradeDataPersistenceTest {
    private static final String SECRET_NAME = "tunnel_control_plane_api_key";
    private static final String SECRET_VALUE = "test-only-upgrade-key-428-to-429";
    private static final String PREFS = "jiti_upgrade_probe";
    private static final String PREF_KEY = "marker";
    private static final String PREF_VALUE = "buddy-2.7.5-428-to-2.7.6-429";
    private static final String FILE_NAME = "jiti-upgrade-probe.txt";

    @Test
    public void seedMarker() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        invokeSecrets(target, "put", new Class<?>[]{Context.class, String.class, String.class},
                target, SECRET_NAME, SECRET_VALUE);
        assertTrue((Boolean) invokeSecrets(target, "has",
                new Class<?>[]{Context.class, String.class}, target, SECRET_NAME));
        assertEquals(SECRET_VALUE, invokeSecrets(target, "get",
                new Class<?>[]{Context.class, String.class}, target, SECRET_NAME));

        SharedPreferences preferences = target.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        assertTrue(preferences.edit().putString(PREF_KEY, PREF_VALUE).commit());

        File marker = new File(target.getFilesDir(), FILE_NAME);
        try (FileOutputStream output = new FileOutputStream(marker, false)) {
            output.write(PREF_VALUE.getBytes(StandardCharsets.UTF_8));
            output.flush();
        }
    }

    @Test
    public void verifyMarker() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue((Boolean) invokeSecrets(target, "has",
                new Class<?>[]{Context.class, String.class}, target, SECRET_NAME));
        assertEquals(SECRET_VALUE, invokeSecrets(target, "get",
                new Class<?>[]{Context.class, String.class}, target, SECRET_NAME));

        SharedPreferences preferences = target.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        assertEquals(PREF_VALUE, preferences.getString(PREF_KEY, null));

        File marker = new File(target.getFilesDir(), FILE_NAME);
        assertTrue("Upgrade marker file is missing", marker.isFile());
        byte[] bytes = new byte[(int) marker.length()];
        try (FileInputStream input = new FileInputStream(marker)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
            assertEquals(bytes.length, offset);
        }
        assertEquals(PREF_VALUE, new String(bytes, StandardCharsets.UTF_8));
    }

    private static Object invokeSecrets(Context target, String methodName,
                                        Class<?>[] parameterTypes, Object... arguments) throws Exception {
        Class<?> secrets = target.getClassLoader().loadClass("app.buddy.assistant.Secrets");
        Method method = secrets.getDeclaredMethod(methodName, parameterTypes);
        method.setAccessible(true);
        try {
            return method.invoke(null, arguments);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw new IllegalStateException(cause);
        }
    }
}
