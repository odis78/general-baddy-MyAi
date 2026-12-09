package app.buddy.assistant.gt;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public class GTProfileSpecTest {
    @Test public void exposesExactlyThreeActiveRemoteProfiles() {
        List<GTProfileSpec> profiles = GTProfileSpec.all();
        assertEquals(3, profiles.size());
        Set<String> ids = new HashSet<>();
        Set<String> tunnelIds = new HashSet<>();
        for (GTProfileSpec spec : profiles) {
            assertTrue(ids.add(spec.id));
            assertTrue(tunnelIds.add(spec.tunnelId));
        }
        assertEquals(new HashSet<>(Arrays.asList(
                "profile-buddy", "profile-bridge", "profile-droidmcp")), ids);
        assertNull(GTProfileSpec.get("profile-rea"));
    }

    @Test public void activeProfilesUseTheirExpectedLaunchFlags() {
        assertEquals("--config", GTProfileSpec.get("profile-buddy").launchFlag);
        assertEquals("--config", GTProfileSpec.get("profile-bridge").launchFlag);
        assertEquals("--config", GTProfileSpec.get("profile-droidmcp").launchFlag);
    }

    @Test public void helperLaunchOrderIsBridgeThenDroidMcp() {
        List<GTProfileSpec> helpers = GTProfileSpec.helperLaunchOrder();
        assertEquals(Arrays.asList("profile-bridge", "profile-droidmcp"),
                Arrays.asList(helpers.get(0).id, helpers.get(1).id));
    }

    @Test public void buddyUsesCanonicalMcpEndpointAndHelpersHaveNoHttpTarget() {
        assertEquals("http://127.0.0.1:8766/mcp",
                GTProfileSpec.get("profile-buddy").localMcpTarget);
        assertNull(GTProfileSpec.get("profile-bridge").localMcpTarget);
        assertNull(GTProfileSpec.get("profile-droidmcp").localMcpTarget);
    }

    @Test public void everyActiveProfileHasIsolatedRuntimeAndDistinctOwnedFiles() {
        Set<String> dirs = new HashSet<>();
        for (GTProfileSpec spec : GTProfileSpec.all()) {
            assertTrue(dirs.add(spec.runtimeDirectory));
            assertFalse(spec.runtimeDirectory.startsWith("/"));
            assertFalse(spec.runtimeDirectory.contains(".."));
            assertFalse(spec.configFile.startsWith("/"));
            assertFalse(spec.healthUrlFile.startsWith("/"));
            assertFalse(spec.launcherPidFile.startsWith("/"));
            assertFalse(spec.tunnelPidFile.startsWith("/"));
        }
    }
}
