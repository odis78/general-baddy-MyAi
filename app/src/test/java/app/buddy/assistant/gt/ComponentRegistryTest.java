package app.buddy.assistant.gt;

import org.junit.Test;
import static org.junit.Assert.*;

public class ComponentRegistryTest {
    @Test public void internalTopologyHasThreeActiveRemoteProfilesAndEmbeddedReaChannel() {
        ComponentRegistry registry = ComponentRegistry.internalBuddyTopology();
        assertEquals(3, count(registry, "remote-"));
        assertNotNull(registry.get("profile-buddy"));
        assertNotNull(registry.get("profile-bridge"));
        assertNotNull(registry.get("profile-droidmcp"));
        assertNull(registry.get("profile-rea"));
        assertNull(registry.get("remote-rea"));
        assertNotNull(registry.get("rea-runtime"));
        assertNotNull(registry.get("rea-channel"));
        assertTrue(registry.get("rea-channel").detail.contains("tunnel_6b0070cbe1508191b1b1463fa6ffeaa2"));
        assertEquals("http://127.0.0.1:8766/mcp", registry.get("buddy-mcp").endpoint);
    }

    @Test public void helperLaunchOrderMatchesActiveInternalTopology() {
        assertEquals(java.util.Arrays.asList("profile-bridge", "profile-droidmcp"),
                ComponentRegistry.helperProfileLaunchOrder());
    }

    private static int count(ComponentRegistry registry, String prefix) {
        int result = 0;
        for (String id : registry.ids()) if (id.startsWith(prefix)) result++;
        return result;
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsDuplicateIds() {
        ComponentSpec spec = new ComponentSpec("x","x","x","x",EvidenceStatus.UNVERIFIED,
                java.util.Collections.<String>emptySet(),false,null);
        new ComponentRegistry(java.util.Arrays.asList(spec,spec));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsUnknownDependencies() {
        ComponentSpec spec = new ComponentSpec("x","x","x","x",EvidenceStatus.UNVERIFIED,
                java.util.Collections.singleton("missing"),false,null);
        new ComponentRegistry(java.util.Collections.singletonList(spec));
    }
}
