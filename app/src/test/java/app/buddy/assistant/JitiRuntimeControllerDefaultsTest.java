package app.buddy.assistant;

import org.junit.Test;
import static org.junit.Assert.*;

public final class JitiRuntimeControllerDefaultsTest {
    @Test public void automaticRecoveryIsOptInOnFreshInstall() {
        assertFalse(JitiRuntimeController.DEFAULT_AUTO_RECOVERY);
        assertFalse(JitiRuntimeController.shouldResumeAfterBoot(
                JitiRuntimeController.DEFAULT_AUTO_RECOVERY, true, true, true));
    }
}
