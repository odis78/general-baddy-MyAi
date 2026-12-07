package app.buddy.assistant;

import org.junit.Test;
import static org.junit.Assert.*;

public class RuntimeStartupPolicyTest {
    @Test public void defersCombinedMainProfileUntilReaIsReadyAndLegacyRouteIsFree() {
        assertTrue(RuntimeStartupPolicy.deferMainUntilReaReady(true, false, false));
        assertTrue(RuntimeStartupPolicy.deferMainUntilReaReady(true, true, true));
        assertFalse(RuntimeStartupPolicy.deferMainUntilReaReady(true, true, false));
        assertFalse(RuntimeStartupPolicy.deferMainUntilReaReady(false, false, false));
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

    @Test public void addsOrRemovesOptionalReaChannelOnlyWhenTheMainProfileIsRunning() {
        assertTrue(RuntimeStartupPolicy.shouldRestartForReaChannelChange(true, false, true));
        assertTrue(RuntimeStartupPolicy.shouldRestartForReaChannelChange(true, true, false));
        assertFalse(RuntimeStartupPolicy.shouldRestartForReaChannelChange(false, false, true));
        assertFalse(RuntimeStartupPolicy.shouldRestartForReaChannelChange(true, true, true));
    }
}
