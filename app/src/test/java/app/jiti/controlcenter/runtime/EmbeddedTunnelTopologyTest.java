package app.jiti.controlcenter.runtime;

import org.junit.Test;
import static org.junit.Assert.*;

import java.util.HashSet;
import java.util.Set;

public final class EmbeddedTunnelTopologyTest {
    @Test public void exactlyThreeProfilesAreActive() {
        assertEquals(3, EmbeddedTunnelTopology.activeProfiles().size());
        Set<String> ids = new HashSet<>();
        for (EmbeddedTunnelTopology.Profile profile : EmbeddedTunnelTopology.activeProfiles()) {
            assertTrue(ids.add(profile.tunnelId));
            assertFalse(profile.healthUrlFile.isEmpty());
            assertTrue(profile.healthUrlFile.endsWith("/health.url"));
        }
    }

    @Test public void reaIsAChannelNotAFourthTunnel() {
        assertEquals("rea", EmbeddedTunnelTopology.REA_CHANNEL);
        assertFalse(EmbeddedTunnelTopology.reaIsSeparateTunnel());
        assertFalse(EmbeddedTunnelTopology.isActiveTunnelId(
                EmbeddedTunnelTopology.LEGACY_REA_ANDROID_TUNNEL_ID));
        assertTrue(EmbeddedTunnelTopology.isLegacyReaAndroidTunnel(
                EmbeddedTunnelTopology.LEGACY_REA_ANDROID_TUNNEL_ID));
    }

    @Test public void buddyMcpPortsRemainStable() {
        assertEquals(8766, EmbeddedTunnelTopology.BUDDY_MCP_PORT);
        assertEquals(8765, EmbeddedTunnelTopology.BUDDY_COMPATIBILITY_PORT);
        assertEquals("http://127.0.0.1:8766/mcp", EmbeddedTunnelTopology.BUDDY_MCP_ENDPOINT);
    }
}
