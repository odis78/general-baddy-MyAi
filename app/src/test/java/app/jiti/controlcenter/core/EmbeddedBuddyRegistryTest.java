package app.jiti.controlcenter.core;

import org.junit.Test;
import app.jiti.controlcenter.runtime.EmbeddedTunnelTopology;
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
        assertTrue(registry.get("rea-android").dependencies.contains("rea-mcp"));
        assertFalse(registry.get("buddy-tunnel").dependencies.contains("rea-android"));
        assertEquals(3, EmbeddedTunnelTopology.activeProfiles().size());
        assertFalse(EmbeddedTunnelTopology.isActiveTunnelId(
                EmbeddedTunnelTopology.LEGACY_REA_ANDROID_TUNNEL_ID));
    }

    @Test public void plannerPreservesBridgeDroidThenReaChannelThenBuddyMainOrder() {
        ComponentRegistry registry = EmbeddedBuddyRegistry.create();
        java.util.LinkedHashSet<String> selected = new java.util.LinkedHashSet<>();
        selected.add("rea-bridge");
        selected.add("droidmcp");
        selected.add("rea-android");
        selected.add("buddy-tunnel");
        java.util.List<String> order = DependencyPlanner.startupOrder(registry, selected);
        assertTrue(order.indexOf("rea-bridge") < order.indexOf("droidmcp"));
        assertTrue(order.indexOf("droidmcp") < order.indexOf("rea-android"));
        assertTrue(order.indexOf("rea-android") < order.indexOf("buddy-tunnel"));
    }

    @Test public void reaRestartDoesNotRestartBuddyMainTunnel() {
        ComponentRegistry registry = EmbeddedBuddyRegistry.create();
        java.util.LinkedHashSet<String> failed = new java.util.LinkedHashSet<>();
        failed.add("rea-android");
        DependencyPlanner.RestartPlan plan = DependencyPlanner.restartPlan(registry, failed);
        assertTrue(plan.affectedComponents.contains("rea-android"));
        assertFalse(plan.affectedComponents.contains("buddy-tunnel"));
        assertFalse(plan.startOrder.contains("buddy-tunnel"));
    }

    @Test public void monitorIsSeparateForegroundServiceAndRuntimeProfilesAreControllable() {
        ComponentRegistry registry = EmbeddedBuddyRegistry.create();
        ComponentSpec monitor = registry.get("jiti-monitor-service");
        assertEquals("JITI foreground monitor", monitor.title);
        assertTrue(monitor.detail.contains("specialUse foreground service"));
        assertTrue(monitor.detail.contains("never runtime process launch/stop"));
        assertEquals(EvidenceStatus.UNVERIFIED, monitor.evidence);
        assertFalse(monitor.title.contains("inside BuddyService"));
        assertTrue(registry.get("tunnels-manager").title.contains("embedded process controller"));
        assertTrue(registry.get("buddy-tunnel").controllable);
        assertTrue(registry.get("rea-bridge").controllable);
        assertTrue(registry.get("droidmcp").controllable);
        assertFalse(registry.get("rea-android").controllable);
        assertTrue(registry.get("jiti-monitor-service").dependencies.contains("jiti-event-store"));
        assertFalse(registry.get("jiti-monitor-service").dependencies.contains("buddy-linux"));
        assertTrue(registry.get("buddy-tunnel").dependencies.contains("buddy-mcp"));
        assertFalse(registry.get("buddy-mcp-auth").dependencies.contains("buddy-linux"));
    }
}
