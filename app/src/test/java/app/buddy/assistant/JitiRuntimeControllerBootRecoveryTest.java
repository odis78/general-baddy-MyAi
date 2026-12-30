package app.buddy.assistant;

import org.junit.Test;

import app.jiti.controlcenter.core.ComponentStatus;
import app.jiti.controlcenter.core.RuntimeSnapshot;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class JitiRuntimeControllerBootRecoveryTest {
    @Test public void disabledAutoRecoveryNeverResumes() {
        assertFalse(JitiRuntimeController.shouldResumeAfterBoot(false, true, true, true));
    }

    @Test public void enabledAutoRecoveryDoesNotResumeWithoutDesiredProfiles() {
        assertFalse(JitiRuntimeController.shouldResumeAfterBoot(true, false, false, false));
    }

    @Test public void enabledAutoRecoveryResumesAnySelectedProfile() {
        assertTrue(JitiRuntimeController.shouldResumeAfterBoot(true, true, false, false));
        assertTrue(JitiRuntimeController.shouldResumeAfterBoot(true, false, true, false));
        assertTrue(JitiRuntimeController.shouldResumeAfterBoot(true, false, false, true));
    }

    @Test public void existingOptionalReaChannelSurvivesTemporaryInstallerProbeFailureOnlyWithLiveProof() {
        assertTrue(JitiRuntimeController.shouldAttachReaChannel(true, false, true, false, true));
        assertFalse(JitiRuntimeController.shouldAttachReaChannel(true, false, true, false, false));
    }

    @Test public void optionalReaChannelIsAddedOnlyWhenReadyAndEnabled() {
        assertFalse(JitiRuntimeController.shouldAttachReaChannel(true, false, false, false, false));
        assertTrue(JitiRuntimeController.shouldAttachReaChannel(true, false, false, true, false));
        assertFalse(JitiRuntimeController.shouldAttachReaChannel(false, false, true, true, true));
        assertFalse(JitiRuntimeController.shouldAttachReaChannel(true, true, true, true, true));
    }
    @Test public void droidMcpLaunchRequiresFreshBridgeIdentityAndDeliveryProof() {
        RuntimeSnapshot ready = new RuntimeSnapshot(
                "rea-bridge", ComponentStatus.READY, 1L, 10, 0, 0, "full readiness");
        assertFalse(JitiRuntimeController.isDroidMcpLaunchAllowed(
                null, true, true, true, true));
        assertFalse(JitiRuntimeController.isDroidMcpLaunchAllowed(
                new RuntimeSnapshot("rea-bridge", ComponentStatus.RUNNING, 1L, 10, 0, 0, "health only"),
                true, true, true, true));
        assertFalse(JitiRuntimeController.isDroidMcpLaunchAllowed(ready, false, true, true, true));
        assertFalse(JitiRuntimeController.isDroidMcpLaunchAllowed(ready, true, false, true, true));
        assertFalse(JitiRuntimeController.isDroidMcpLaunchAllowed(ready, true, true, false, true));
        assertFalse(JitiRuntimeController.isDroidMcpLaunchAllowed(ready, true, true, true, false));
        assertTrue(JitiRuntimeController.isDroidMcpLaunchAllowed(ready, true, true, true, true));
    }

}
