package app.buddy.assistant;

import org.junit.Test;
import static org.junit.Assert.*;

public class RuntimeStartupPolicyTest {
    @Test public void enablesReaOnlyWhenReadyOrAlreadyConfigured() {
        assertTrue(RuntimeStartupPolicy.shouldEnableReaChannel(true, true, false, false));
        assertFalse(RuntimeStartupPolicy.shouldEnableReaChannel(true, false, false, false));
        assertTrue(RuntimeStartupPolicy.shouldEnableReaChannel(true, false, false, true));
        assertFalse(RuntimeStartupPolicy.shouldEnableReaChannel(true, true, true, true));
        assertFalse(RuntimeStartupPolicy.shouldEnableReaChannel(false, true, false, true));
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
