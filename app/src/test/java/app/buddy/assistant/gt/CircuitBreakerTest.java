package app.buddy.assistant.gt;

import org.junit.Test;
import static org.junit.Assert.*;

public class CircuitBreakerTest {
    @Test public void opensAfterRepeatedSameFailureAndAllowsHalfOpenProbe() {
        CircuitBreaker b = new CircuitBreaker(2,1000);
        b.recordFailure("readiness",10);
        assertEquals(CircuitBreaker.State.CLOSED,b.state());
        b.recordFailure("readiness",20);
        assertEquals(CircuitBreaker.State.OPEN,b.state());
        assertFalse(b.mayProbe(1019));
        assertTrue(b.mayProbe(1020));
        assertEquals(CircuitBreaker.State.HALF_OPEN,b.state());
        b.recordSuccess();
        assertEquals(CircuitBreaker.State.CLOSED,b.state());
    }
    @Test public void changedFailureSignatureResetsConsecutiveCount() {
        CircuitBreaker b = new CircuitBreaker(2,1000);
        b.recordFailure("dns",1);
        b.recordFailure("permission",2);
        assertEquals(1,b.consecutiveFailures());
        assertEquals(CircuitBreaker.State.CLOSED,b.state());
    }
}
