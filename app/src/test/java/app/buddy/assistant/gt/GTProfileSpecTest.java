package app.buddy.assistant.gt;

import org.junit.Test;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

public class GTProfileSpecTest {
    @Test public void exposesExactlyThreeActiveRemoteProfiles() {
        List<GTProfileSpec> profiles=GTProfileSpec.all();
        assertEquals(3,profiles.size());
        Set<String> ids=new HashSet<>(),tunnels=new HashSet<>();
        for(GTProfileSpec p:profiles){assertTrue(ids.add(p.id));assertTrue(tunnels.add(p.tunnelId));}
        assertEquals(new HashSet<>(Arrays.asList("profile-buddy","profile-bridge","profile-droidmcp")),ids);
        assertNull(GTProfileSpec.get("profile-rea"));
    }
    @Test public void allActiveProfilesUseCanonicalConfigFlag() {
        for(GTProfileSpec p:GTProfileSpec.all())assertEquals("--config",p.launchFlag);
    }
    @Test public void helperLaunchOrderIsBridgeThenDroidMcp() {
        List<GTProfileSpec> h=GTProfileSpec.helperLaunchOrder();
        assertEquals(Arrays.asList("profile-bridge","profile-droidmcp"),Arrays.asList(h.get(0).id,h.get(1).id));
    }
    @Test public void buddyUsesCanonicalMcpEndpointAndNoOtherProfileDoes() {
        assertEquals("http://127.0.0.1:8766/mcp",GTProfileSpec.get("profile-buddy").localMcpTarget);
        assertNull(GTProfileSpec.get("profile-bridge").localMcpTarget);
        assertNull(GTProfileSpec.get("profile-droidmcp").localMcpTarget);
    }
    @Test public void everyActiveProfileHasIsolatedRuntimeAndDistinctOwnedFiles() {
        Set<String> dirs=new HashSet<>(),configs=new HashSet<>(),health=new HashSet<>(),launchers=new HashSet<>(),pids=new HashSet<>();
        for(GTProfileSpec p:GTProfileSpec.all()){
            assertTrue(dirs.add(p.runtimeDirectory));assertTrue(configs.add(p.runtimeDirectory+"/"+p.configFile));
            assertTrue(health.add(p.runtimeDirectory+"/"+p.healthUrlFile));assertTrue(launchers.add(p.runtimeDirectory+"/"+p.launcherPidFile));
            assertTrue(pids.add(p.runtimeDirectory+"/"+p.tunnelPidFile));
            assertFalse(p.runtimeDirectory.startsWith("/"));assertFalse(p.runtimeDirectory.contains(".."));
            assertFalse(p.configFile.startsWith("/"));assertFalse(p.healthUrlFile.startsWith("/"));
            assertFalse(p.launcherPidFile.startsWith("/"));assertFalse(p.tunnelPidFile.startsWith("/"));
        }
    }
    @Test public void legacyReaTunnelIdentityIsRetainedButNotActive() {
        assertEquals("tunnel_6b0070cbe1508191b1b1463fa6ffeaa2",GTProfileSpec.LEGACY_REA_TUNNEL_ID);
        assertFalse(GTProfileSpec.all().stream().anyMatch(p->p.tunnelId.equals(GTProfileSpec.LEGACY_REA_TUNNEL_ID)));
    }
}