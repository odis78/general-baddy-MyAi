package app.buddy.assistant;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ToolsScreenTargetTest {
    @Test public void physicalScreenRequiresExplicitUserTarget() throws Exception {
        assertTrue(Tools.usesUserScreen("read_screen", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("screenshot", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("tap", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("long_press", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("swipe", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("open_url", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("wait_for", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("collect", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("find", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("scroll", new JSONObject().put("screen", "USER")));
        assertTrue(Tools.usesUserScreen("open_app", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("do_steps", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("type_text", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("press", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("point_out", new JSONObject().put("screen", "user")));
        assertTrue(Tools.usesUserScreen("routine", new JSONObject().put("screen", "user")));
        assertFalse(Tools.usesUserScreen("tap", new JSONObject()));
        assertFalse(Tools.usesUserScreen("tap", new JSONObject().put("screen", "own")));
        assertFalse(Tools.usesUserScreen("phone_shell", new JSONObject().put("screen", "user")));
        assertFalse(Tools.usesUserScreen("routine", new JSONObject().put("screen", "user")));
        assertFalse(Tools.usesUserScreen("confirm", new JSONObject().put("screen", "user")));
    }

    @Test public void malformedOrMissingArgumentsDoNotSelectPhysicalScreen() {
        assertFalse(Tools.usesUserScreen("tap", null));
        assertFalse(Tools.usesUserScreen(null, new JSONObject().put("screen", "user")));
    }
}
