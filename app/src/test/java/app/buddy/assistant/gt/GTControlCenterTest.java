package app.buddy.assistant.gt;

import org.junit.Test;
import java.util.Collections;
import static org.junit.Assert.*;

public class GTControlCenterTest {
    @Test public void oneControllerOwnsRegistryPlannerAndRecovery() {
        GTControlCenter control = new GTControlCenter(ComponentRegistry.internalBuddyTopology());
        assertEquals(4, control.registry().all().stream().filter(s -> s.id.startsWith("profile-")).count());
        assertEquals(CircuitBreaker.State.CLOSED, control.breakerState("profile-buddy"));
        assertFalse(control.lockedCommandGate().mayExecute("start", true, true, true));
    }
    @Test public void permanentFailureIsNotRetried() {
        GTControlCenter control = new GTControlCenter(ComponentRegistry.internalBuddyTopology());
        RecoveryPolicy.Decision d = control.onFailure("profile-buddy",
                RecoveryPolicy.ErrorClass.AUTHENTICATION, 0, "401", 100L);
        assertFalse(d.retry);
        assertTrue(d.openCircuit);
    }
    @Test public void repeatedFailureOpensCircuitUntilCooldown() {
        GTControlCenter control = new GTControlCenter(ComponentRegistry.internalBuddyTopology(),
                new RecoveryPolicy(4,1000,8000), 2, 5000);
        assertTrue(control.mayAttempt("profile-buddy", 100));
        assertTrue(control.onFailure("profile-buddy", RecoveryPolicy.ErrorClass.TRANSIENT, 0, "timeout", 100).retry);
        RecoveryPolicy.Decision opened = control.onFailure("profile-buddy",
                RecoveryPolicy.ErrorClass.TRANSIENT, 1, "timeout", 200);
        assertFalse(opened.retry);
        assertFalse(control.mayAttempt("profile-buddy", 5199));
        assertTrue(control.mayAttempt("profile-buddy", 5200));
    }
    @Test public void successResetsBreaker() {
        GTControlCenter control = new GTControlCenter(ComponentRegistry.internalBuddyTopology());
        control.onFailure("profile-buddy", RecoveryPolicy.ErrorClass.TRANSIENT, 0, "timeout", 100L);
        control.onSuccess("profile-buddy");
        assertEquals(CircuitBreaker.State.CLOSED, control.breakerState("profile-buddy"));
    }
}
