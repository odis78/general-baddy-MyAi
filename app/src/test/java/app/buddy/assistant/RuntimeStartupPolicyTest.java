package app.buddy.assistant;

import org.junit.Test;
import static org.junit.Assert.*;

public class RuntimeStartupPolicyTest {
    @Test public void enablesReaOnlyWhenRuntimeIsReadyAndNoLegacyConflict() {
        assertTrue(RuntimeStartupPolicy.shouldEnableReaChannel(true, true, false));
        assertFalse(RuntimeStartupPolicy.shouldEnableReaChannel(true, false, false));
        assertFalse(RuntimeStartupPolicy.shouldEnableReaChannel(true, true, true));
        assertFalse(RuntimeStartupPolicy.shouldEnableReaChannel(false, true, false));
    }

    @Test public void doesNotRestartAHealthyProfileWhenPreferenceMatches() {
        assertFalse(RuntimeStartupPolicy.shouldRestartForReaChannelChange(true, true, true));
        assertFalse(RuntimeStartupPolicy.shouldRestartForReaChannelChange(true, false, false));
    }

    @Test public void restartsOnlyWhenAChangedProfileIsAlreadyRunning() {
        assertTrue(RuntimeStartupPolicy.shouldRestartForReaChannelChange(true, true, false));
        assertTrue(RuntimeStartupPolicy.shouldRestartForReaChannelChange(true, false, true));
        assertFalse(RuntimeStartupPolicy.shouldRestartForReaChannelChange(false, true, false));
    }
}
