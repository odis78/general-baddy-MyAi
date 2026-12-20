package app.buddy.assistant;

import org.junit.Test;

import app.jiti.controlcenter.core.ComponentStatus;
import app.jiti.controlcenter.core.RuntimeSnapshot;

import static org.junit.Assert.*;

public class JitiRuntimeControllerReadyEvidenceTest {
    private RuntimeSnapshot readySnapshot() {
        return new RuntimeSnapshot("droidmcp", ComponentStatus.READY,
                1000L, 12345, 0, 0, "previously ready");
    }

    @Test public void cachedReadyIsNotTrustedWhenProcessIdentityIsMissing() {
        assertFalse(JitiRuntimeController.isCachedReadySnapshotTrusted(
                readySnapshot(), false, true, true, true));
    }

    @Test public void cachedReadyIsNotTrustedWhenHealthIsNoLongerReady() {
        assertFalse(JitiRuntimeController.isCachedReadySnapshotTrusted(
                readySnapshot(), true, false, true, true));
    }

    @Test public void cachedReadyIsNotTrustedWhenMcpDiscoveryIsIncomplete() {
        assertFalse(JitiRuntimeController.isCachedReadySnapshotTrusted(
                readySnapshot(), true, true, false, true));
    }

    @Test public void cachedReadyIsNotTrustedBeforeRemoteDeliveryIsAccepted() {
        assertFalse(JitiRuntimeController.isCachedReadySnapshotTrusted(
                readySnapshot(), true, true, true, false));
    }

    @Test public void cachedReadyCanBeReusedOnlyWithAllCurrentEvidence() {
        assertTrue(JitiRuntimeController.isCachedReadySnapshotTrusted(
                readySnapshot(), true, true, true, true));
    }

    @Test public void missingSnapshotCannotBeTrustedEvenWhenLiveSignalsArePositive() {
        assertFalse(JitiRuntimeController.isCachedReadySnapshotTrusted(
                null, true, true, true, true));
    }

    @Test public void nonReadySnapshotCannotUseReadyShortcut() {
        RuntimeSnapshot notReady = new RuntimeSnapshot("droidmcp", ComponentStatus.NOT_READY,
                1000L, 12345, 1, 0, "discovery incomplete");
        assertFalse(JitiRuntimeController.isCachedReadySnapshotTrusted(
                notReady, true, true, true, true));
    }
}
