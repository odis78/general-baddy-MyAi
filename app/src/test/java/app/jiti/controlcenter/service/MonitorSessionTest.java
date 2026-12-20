package app.jiti.controlcenter.service;

import org.junit.Test;

import static org.junit.Assert.*;

public class MonitorSessionTest {

    @Test
    public void currentSessionCallbackRuns() {
        MonitorSession session = new MonitorSession();
        long token = session.begin();
        int[] calls = {0};

        assertTrue(session.runIfCurrent(token, () -> calls[0]++));
        assertEquals(1, calls[0]);
    }

    @Test
    public void callbackDoesNotRunAfterStop() {
        MonitorSession session = new MonitorSession();
        long token = session.begin();
        session.invalidate();
        int[] calls = {0};

        assertFalse(session.runIfCurrent(token, () -> calls[0]++));
        assertEquals(0, calls[0]);
    }

    @Test
    public void staleCallbackDoesNotRunAfterRestart() {
        MonitorSession session = new MonitorSession();
        long oldToken = session.begin();
        session.invalidate();
        long newToken = session.begin();
        int[] calls = {0};

        assertFalse(session.runIfCurrent(oldToken, () -> calls[0]++));
        assertEquals(0, calls[0]);
        assertTrue(session.runIfCurrent(newToken, () -> calls[0]++));
        assertEquals(1, calls[0]);
    }

    @Test
    public void repeatedInvalidationKeepsSessionInactive() {
        MonitorSession session = new MonitorSession();
        long token = session.begin();
        session.invalidate();
        session.invalidate();

        assertFalse(session.runIfCurrent(token, () -> fail("stale callback executed")));
    }
}
