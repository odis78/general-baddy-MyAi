package app.buddy.assistant;

import org.junit.Test;

import java.io.File;
import java.util.Arrays;

import static org.junit.Assert.*;

public final class RuntimeProfileWriterTest {
    @Test public void buddyProfileAlwaysKeepsMainChannel() {
        String yaml = RuntimeProfileWriter.renderBuddyProfile(
                "tunnel_6b02e7e420948191a1829df4a5373d20",
                new File("/tmp/buddy-runtime"));
        assertTrue(yaml.contains("    - channel: main\n"));
        assertFalse(yaml.contains("    - channel: rea\n"));
    }

    @Test public void reaIsAddedAsOptionalChannelWithoutCreatingAnotherTunnel() {
        String yaml = RuntimeProfileWriter.renderBuddyProfile(
                "tunnel_6b02e7e420948191a1829df4a5373d20",
                new File("/tmp/buddy-runtime"),
                Arrays.asList("/usr/bin/node", "/root/rea/scripts/rea.mjs", "mcp"));
        assertTrue(yaml.contains("    - channel: main\n"));
        assertTrue(yaml.contains("    - channel: rea\n"));
        assertEquals(1, count(yaml, "tunnel_id:"));
        assertEquals(1, count(yaml, "    - channel: rea\n"));
    }

    private static int count(String text, String value) {
        int count = 0;
        int offset = 0;
        while ((offset = text.indexOf(value, offset)) >= 0) {
            count++;
            offset += value.length();
        }
        return count;
    }
}
