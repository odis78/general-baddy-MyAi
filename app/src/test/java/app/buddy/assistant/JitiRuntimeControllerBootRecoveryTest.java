package app.buddy.assistant;

import org.junit.Test;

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
}
