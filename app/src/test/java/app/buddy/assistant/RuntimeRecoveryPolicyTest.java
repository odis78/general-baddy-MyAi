package app.buddy.assistant;

import org.junit.Test;
import static org.junit.Assert.*;

public class RuntimeRecoveryPolicyTest {
    @Test public void exponentialDelayIsCappedAndResettable() {
        RuntimeRecoveryPolicy policy = new RuntimeRecoveryPolicy(1000, 8000);
        assertEquals(1000, policy.nextDelayMillis());
        assertEquals(2000, policy.nextDelayMillis());
        assertEquals(4000, policy.nextDelayMillis());
        assertEquals(8000, policy.nextDelayMillis());
        assertEquals(8000, policy.nextDelayMillis());
        assertEquals(5, policy.failures());
        assertTrue(policy.canRetry());
        policy.reset();
        assertEquals(0, policy.failures());
        assertEquals(1000, policy.nextDelayMillis());
    }

    @Test public void stopsAfterFiniteRetryBudgetUntilReset() {
        RuntimeRecoveryPolicy policy = new RuntimeRecoveryPolicy(1000, 8000);
        for (int i = 0; i < RuntimeRecoveryPolicy.MAX_ATTEMPTS; i++) {
            assertTrue(policy.canRetry());
            policy.nextDelayMillis();
        }
        assertFalse(policy.canRetry());
        assertTrue(policy.isExhausted());
        assertEquals(RuntimeRecoveryPolicy.MAX_ATTEMPTS, policy.failures());
        assertEquals(8000, policy.nextDelayMillis());
        assertEquals(RuntimeRecoveryPolicy.MAX_ATTEMPTS, policy.failures());
        policy.reset();
        assertTrue(policy.canRetry());
    }

    @Test public void peekingAtNextDelayDoesNotConsumeRetryBudget() {
        RuntimeRecoveryPolicy policy = new RuntimeRecoveryPolicy(1000, 8000);
        assertEquals(1000, policy.peekNextDelayMillis());
        assertEquals(0, policy.failures());
        assertEquals(1000, policy.nextDelayMillis());
        assertEquals(1, policy.failures());
        assertEquals(2000, policy.peekNextDelayMillis());
        assertEquals(1, policy.failures());
    }

    @Test public void componentBudgetsAreIndependent() {
        RuntimeRecoveryPolicy rea = new RuntimeRecoveryPolicy(1000, 8000);
        RuntimeRecoveryPolicy bridge = new RuntimeRecoveryPolicy(1000, 8000);
        RuntimeRecoveryPolicy droid = new RuntimeRecoveryPolicy(1000, 8000);

        for (int i = 0; i < RuntimeRecoveryPolicy.MAX_ATTEMPTS; i++) {
            rea.nextDelayMillis();
        }

        assertFalse(rea.canRetry());
        assertTrue(bridge.canRetry());
        assertTrue(droid.canRetry());
        assertEquals(0, bridge.failures());
        assertEquals(0, droid.failures());

        bridge.nextDelayMillis();
        assertEquals(1, bridge.failures());
        assertEquals(0, droid.failures());
        assertEquals(RuntimeRecoveryPolicy.MAX_ATTEMPTS, rea.failures());
    }

    @Test public void rejectsInvalidDelayBounds() {
        try {
            new RuntimeRecoveryPolicy(0, 1000);
            fail("zero initial delay accepted");
        } catch (IllegalArgumentException expected) { }
        try {
            new RuntimeRecoveryPolicy(2000, 1000);
            fail("max below initial accepted");
        } catch (IllegalArgumentException expected) { }
    }
}
