package app.buddy.assistant.gt;

import org.junit.Test;
import static org.junit.Assert.*;

public class RecoveryPolicyTest {
    @Test public void retriesTransientWithCappedBackoff() {
        RecoveryPolicy p = new RecoveryPolicy(3,1000,4000);
        assertEquals(1000,p.decide(RecoveryPolicy.ErrorClass.TRANSIENT,0).delayMillis);
        assertEquals(2000,p.decide(RecoveryPolicy.ErrorClass.TRANSIENT,1).delayMillis);
        assertEquals(4000,p.decide(RecoveryPolicy.ErrorClass.TRANSIENT,2).delayMillis);
        assertFalse(p.decide(RecoveryPolicy.ErrorClass.TRANSIENT,3).retry);
    }
    @Test public void permanentErrorsOpenCircuitWithoutRetry() {
        RecoveryPolicy p = new RecoveryPolicy(3,1000,4000);
        assertTrue(p.decide(RecoveryPolicy.ErrorClass.AUTHENTICATION,0).openCircuit);
        assertFalse(p.decide(RecoveryPolicy.ErrorClass.PERMISSION,0).retry);
        assertFalse(p.decide(RecoveryPolicy.ErrorClass.CONFIGURATION,0).retry);
    }
}
