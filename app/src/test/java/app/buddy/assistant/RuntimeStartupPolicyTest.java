package app.buddy.assistant;

import org.junit.Test;
import static org.junit.Assert.*;

public class RuntimeStartupPolicyTest {
    @Test public void defersMainTunnelWhileEnabledReaRuntimeIsNotReady() {
        assertTrue(RuntimeStartupPolicy.deferMainUntilReaReady(true, false));
    }

    @Test public void startsMainTunnelWhenReaIsReady() {
        assertFalse(RuntimeStartupPolicy.deferMainUntilReaReady(true, true));
    }

    @Test public void doesNotBlockMainTunnelWhenReaIsDisabled() {
        assertFalse(RuntimeStartupPolicy.deferMainUntilReaReady(false, false));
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

    @Test public void disabledReaChannelNeverForcesAnEnableRestart() {
        assertFalse(RuntimeStartupPolicy.shouldRestartMainToEnableRea(false, false));
        assertFalse(RuntimeStartupPolicy.shouldRestartMainToEnableRea(false, true));
        assertTrue(RuntimeStartupPolicy.shouldRestartMainToEnableRea(true, false));
        assertFalse(RuntimeStartupPolicy.shouldRestartMainToEnableRea(true, true));
    }
}
