package app.buddy.assistant;

import app.jiti.controlcenter.core.ComponentStatus;
import app.jiti.controlcenter.core.RuntimeSnapshot;

import org.junit.Test;

import static org.junit.Assert.*;

public class JitiRuntimeReadinessTest {
    private static RuntimeSnapshot snapshot(String id, ComponentStatus status) {
        return new RuntimeSnapshot(id, status, 1L, 123, 0, 0, "test");
    }

    private static boolean ready(RuntimeSnapshot mcp, RuntimeSnapshot auth,
                                 RuntimeSnapshot tools, RuntimeSnapshot linux,
                                 RuntimeSnapshot bridge, RuntimeSnapshot droid,
                                 RuntimeSnapshot tunnel, RuntimeSnapshot rea,
                                 boolean reaEnabled) {
        return JitiRuntimeController.areRequiredComponentsReady(
                mcp, auth, tools, linux, bridge, droid, tunnel, rea, reaEnabled);
    }

    @Test public void allRequiredComponentsMustBeReadyForSuccessfulStart() {
        assertTrue(ready(snapshot("buddy-mcp", ComponentStatus.READY),
                snapshot("buddy-mcp-auth", ComponentStatus.READY),
                snapshot("buddy-tools", ComponentStatus.READY),
                snapshot("buddy-linux", ComponentStatus.AVAILABLE),
                snapshot("rea-bridge", ComponentStatus.READY),
                snapshot("droidmcp", ComponentStatus.READY),
                snapshot("buddy-tunnel", ComponentStatus.READY),
                snapshot("rea-android", ComponentStatus.READY), true));
    }

    @Test public void missingBuddyMcpAuthenticationBlocksSuccess() {
        assertFalse(ready(snapshot("buddy-mcp", ComponentStatus.READY), null,
                snapshot("buddy-tools", ComponentStatus.READY),
                snapshot("buddy-linux", ComponentStatus.AVAILABLE),
                snapshot("rea-bridge", ComponentStatus.READY),
                snapshot("droidmcp", ComponentStatus.READY),
                snapshot("buddy-tunnel", ComponentStatus.READY),
                snapshot("rea-android", ComponentStatus.READY), true));
    }

    @Test public void incompleteBuddyToolCatalogBlocksSuccess() {
        assertFalse(ready(snapshot("buddy-mcp", ComponentStatus.READY),
                snapshot("buddy-mcp-auth", ComponentStatus.READY),
                snapshot("buddy-tools", ComponentStatus.NOT_READY),
                snapshot("buddy-linux", ComponentStatus.AVAILABLE),
                snapshot("rea-bridge", ComponentStatus.READY),
                snapshot("droidmcp", ComponentStatus.READY),
                snapshot("buddy-tunnel", ComponentStatus.READY),
                snapshot("rea-android", ComponentStatus.READY), true));
    }

    @Test public void missingLinuxRuntimeBlocksSuccess() {
        assertFalse(ready(snapshot("buddy-mcp", ComponentStatus.READY),
                snapshot("buddy-mcp-auth", ComponentStatus.READY),
                snapshot("buddy-tools", ComponentStatus.READY),
                snapshot("buddy-linux", ComponentStatus.UNAVAILABLE),
                snapshot("rea-bridge", ComponentStatus.READY),
                snapshot("droidmcp", ComponentStatus.READY),
                snapshot("buddy-tunnel", ComponentStatus.READY),
                snapshot("rea-android", ComponentStatus.READY), true));
    }

    @Test public void disabledOptionalReaMayRemainStopped() {
        assertTrue(ready(snapshot("buddy-mcp", ComponentStatus.READY),
                snapshot("buddy-mcp-auth", ComponentStatus.READY),
                snapshot("buddy-tools", ComponentStatus.READY),
                snapshot("buddy-linux", ComponentStatus.AVAILABLE),
                snapshot("rea-bridge", ComponentStatus.READY),
                snapshot("droidmcp", ComponentStatus.READY),
                snapshot("buddy-tunnel", ComponentStatus.READY),
                snapshot("rea-android", ComponentStatus.STOPPED), false));
    }

    @Test public void enabledReaMustBeReady() {
        assertFalse(ready(snapshot("buddy-mcp", ComponentStatus.READY),
                snapshot("buddy-mcp-auth", ComponentStatus.READY),
                snapshot("buddy-tools", ComponentStatus.READY),
                snapshot("buddy-linux", ComponentStatus.AVAILABLE),
                snapshot("rea-bridge", ComponentStatus.READY),
                snapshot("droidmcp", ComponentStatus.READY),
                snapshot("buddy-tunnel", ComponentStatus.READY),
                snapshot("rea-android", ComponentStatus.STOPPED), true));
    }

    @Test public void droidReadinessIsDowngradedWhenBridgeLosesReady() {
        assertTrue(JitiRuntimeController.shouldDowngradeDroidReadiness(
                snapshot("droidmcp", ComponentStatus.READY),
                snapshot("rea-bridge", ComponentStatus.NOT_READY)));
        assertTrue(JitiRuntimeController.shouldDowngradeDroidReadiness(
                snapshot("droidmcp", ComponentStatus.READY), null));
        assertFalse(JitiRuntimeController.shouldDowngradeDroidReadiness(
                snapshot("droidmcp", ComponentStatus.RUNNING),
                snapshot("rea-bridge", ComponentStatus.NOT_READY)));
        assertFalse(JitiRuntimeController.shouldDowngradeDroidReadiness(
                snapshot("droidmcp", ComponentStatus.READY),
                snapshot("rea-bridge", ComponentStatus.READY)));
    }
}
