package app.jiti.controlcenter.core;

import org.junit.Test;
import static org.junit.Assert.*;

public final class EmbeddedBuddyRegistryTest {
    @Test public void retainsOriginalRegistrySizeWithoutActivatingTermux() {
        ComponentRegistry registry = EmbeddedBuddyRegistry.create();
        assertEquals(44, registry.all().size());
        for (ComponentSpec spec : registry.all()) {
            if (!spec.id.startsWith("termux")) {
                assertFalse(spec.dependencies.contains("termux"));
                assertFalse(spec.dependencies.contains("termux-run-command"));
                assertFalse(spec.dependencies.contains("termux-python"));
                assertFalse(spec.dependencies.contains("termux-curl"));
            }
        }
        assertTrue(registry.get("termux").title.startsWith("Legacy reference:"));
        assertTrue(registry.get("termux-run-command").title.startsWith("Legacy reference:"));
    }

    @Test public void reaAndroidIsMappedToBuddyChannelAndNotSeparateTunnel() {
        ComponentRegistry registry = EmbeddedBuddyRegistry.create();
        assertTrue(registry.get("rea-android").title.contains("inside Buddy main tunnel"));
        assertTrue(registry.get("remote-tunnel-rea").title.contains("Legacy"));
        assertEquals(3, EmbeddedTunnelTopology.activeProfiles().size());
        assertFalse(EmbeddedTunnelTopology.isActiveTunnelId(
                EmbeddedTunnelTopology.LEGACY_REA_ANDROID_TUNNEL_ID));
    }

    @Test public void monitorAndProcessControllerBelongToBuddy() {
        ComponentRegistry registry = EmbeddedBuddyRegistry.create();
        assertTrue(registry.get("jiti-monitor-service").title.contains("inside BuddyService"));
        assertTrue(registry.get("tunnels-manager").title.contains("embedded process controller"));
    }
}
