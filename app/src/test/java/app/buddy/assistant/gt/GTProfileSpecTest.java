package app.buddy.assistant.gt;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public class GTProfileSpecTest {
    @Test public void exposesExactlyFourHistoricalRemoteProfiles() {
        List<GTProfileSpec> profiles = GTProfileSpec.all();
        assertEquals(4, profiles.size());
        Set<String> ids = new HashSet<>();
        Set<String> tunnelIds = new HashSet<>();
        for (GTProfileSpec spec : profiles) {
            assertTrue(ids.add(spec.id));
            assertTrue(tunnelIds.add(spec.tunnelId));
        }
        assertEquals(new HashSet<>(Arrays.asList(
                "profile-buddy", "profile-bridge", "profile-droidmcp", "profile-rea")), ids);
    }

    @Test public void preservesHistoricalLaunchFlagDifferenceForRea() {
        assertEquals("--config", GTProfileSpec.get("profile-buddy").launchFlag);
        assertEquals("--config", GTProfileSpec.get("profile-bridge").launchFlag);
        assertEquals("--config", GTProfileSpec.get("profile-droidmcp").launchFlag);
        assertEquals("--profile-file", GTProfileSpec.get("profile-rea").launchFlag);
    }

    @Test public void helperLaunchOrderIsBridgeDroidThenRea() {
        List<GTProfileSpec> helpers = GTProfileSpec.helperLaunchOrder();
        assertEquals(Arrays.asList("profile-bridge", "profile-droidmcp", "profile-rea"),
                Arrays.asList(helpers.get(0).id, helpers.get(1).id, helpers.get(2).id));
    }

    @Test public void buddyUsesCanonicalMcpEndpointAndNoOtherProfileDoes() {
        assertEquals("http://127.0.0.1:8766/mcp",
                GTProfileSpec.get("profile-buddy").localMcpTarget);
        assertNull(GTProfileSpec.get("profile-bridge").localMcpTarget);
        assertNull(GTProfileSpec.get("profile-droidmcp").localMcpTarget);
        assertNull(GTProfileSpec.get("profile-rea").localMcpTarget);
    }

    @Test public void everyProfileHasIsolatedRuntimeAndDistinctOwnedFiles() {
        Set<String> dirs = new HashSet<>();
        Set<String> configPaths = new HashSet<>();
        Set<String> healthPaths = new HashSet<>();
        Set<String> launcherPids = new HashSet<>();
        Set<String> tunnelPids = new HashSet<>();
        for (GTProfileSpec spec : GTProfileSpec.all()) {
            assertTrue(dirs.add(spec.runtimeDirectory));
            assertTrue(configPaths.add(spec.runtimeDirectory + "/" + spec.configFile));
            assertTrue(healthPaths.add(spec.runtimeDirectory + "/" + spec.healthUrlFile));
            assertTrue(launcherPids.add(spec.runtimeDirectory + "/" + spec.launcherPidFile));
            assertTrue(tunnelPids.add(spec.runtimeDirectory + "/" + spec.tunnelPidFile));
            assertFalse(spec.runtimeDirectory.startsWith("/"));
            assertFalse(spec.runtimeDirectory.contains(".."));
            assertFalse(spec.configFile.startsWith("/"));
            assertFalse(spec.healthUrlFile.startsWith("/"));
            assertFalse(spec.launcherPidFile.startsWith("/"));
            assertFalse(spec.tunnelPidFile.startsWith("/"));
        }
    }

    @Test public void reaProfileRetainsItsHistoricalRemoteIdentityAndIsolatedPaths() {
        GTProfileSpec rea = GTProfileSpec.get("profile-rea");
        assertEquals("tunnel_6b0070cbe1508191b1b1463fa6ffeaa2", rea.tunnelId);
        assertEquals("rea-android-tunnel", rea.runtimeDirectory);
        assertEquals("rea-android.yaml", rea.configFile);
        assertEquals(3, rea.helperLaunchOrder);
    }
}