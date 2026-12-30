package app.jiti.controlcenter.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class InFlightGateTest {
    @Test public void rejectsDuplicateAcquisitionUntilReleased() {
        InFlightGate gate = new InFlightGate();
        assertTrue(gate.tryAcquire());
        assertTrue(gate.isInFlight());
        assertFalse(gate.tryAcquire());
        gate.release();
        assertFalse(gate.isInFlight());
        assertTrue(gate.tryAcquire());
    }

    @Test public void releaseIsIdempotent() {
        InFlightGate gate = new InFlightGate();
        gate.release();
        gate.release();
        assertFalse(gate.isInFlight());
        assertTrue(gate.tryAcquire());
    }

    @Test public void stopCanQueueBehindActiveOperationAndKeepsGateHeld() {
        InFlightGate gate = new InFlightGate();
        assertTrue(gate.tryAcquire());
        assertTrue(gate.tryQueueStop(false));
        assertFalse(gate.tryAcquire());
        gate.release();
        assertTrue(gate.isInFlight());
        gate.markStopStarted(false);
        gate.releaseStop(false);
        assertFalse(gate.isInFlight());
        assertTrue(gate.tryAcquire());
    }

    @Test public void terminalStopCanSupersedeQueuedRestarts() {
        InFlightGate gate = new InFlightGate();
        assertTrue(gate.tryAcquire());
        assertTrue(gate.tryQueueStop(false));
        assertTrue(gate.tryQueueStop(false));
        assertTrue(gate.tryQueueStop(true));
        assertFalse(gate.tryQueueStop(false));
        assertFalse(gate.tryQueueStop(true));
        gate.release();
        gate.markStopStarted(false);
        gate.releaseStop(false);
        gate.markStopStarted(false);
        gate.releaseStop(false);
        gate.markStopStarted(true);
        gate.releaseStop(true);
        assertFalse(gate.isInFlight());
    }

    @Test public void restartCannotQueueAfterTerminalStopHasBeenRequested() {
        InFlightGate gate = new InFlightGate();
        assertTrue(gate.tryAcquire());
        assertTrue(gate.tryQueueStop(true));
        assertFalse(gate.tryQueueStop(false));
        gate.release();
        gate.markStopStarted(true);
        gate.releaseStop(true);
        assertFalse(gate.isInFlight());
    }

    @Test public void duplicateTerminalStopIsRejectedWhileTerminalStopIsActive() {
        InFlightGate gate = new InFlightGate();
        assertTrue(gate.tryQueueStop(true));
        gate.markStopStarted(true);
        assertFalse(gate.tryQueueStop(true));
        assertFalse(gate.tryQueueStop(false));
        gate.releaseStop(true);
        assertFalse(gate.isInFlight());
    }

    @Test public void stopCanAcquireIdleGateAndReleaseIt() {
        InFlightGate gate = new InFlightGate();
        assertTrue(gate.tryQueueStop(true));
        assertFalse(gate.tryAcquire());
        gate.markStopStarted(true);
        gate.releaseStop(true);
        assertFalse(gate.isInFlight());
    }

    @Test public void rejectedStopReservationCanBeRolledBackWithoutReleasingActiveWork() {
        InFlightGate gate = new InFlightGate();
        assertTrue(gate.tryAcquire());
        assertTrue(gate.tryQueueStop(false));
        gate.cancelQueuedStop(false);
        assertTrue(gate.isInFlight());
        gate.release();
        assertFalse(gate.isInFlight());
    }

    @Test public void userStartQueuesBehindAndSupersedesMonitorOnlyWork() {
        InFlightGate gate = new InFlightGate();
        assertTrue(gate.tryAcquire("monitor"));
        assertTrue(gate.isMonitorActive());
        assertEquals(InFlightGate.StartAdmission.QUEUED_BEHIND_MONITOR, gate.tryAcquireStart());
        assertEquals(InFlightGate.StartAdmission.REJECTED, gate.tryAcquireStart());
        assertFalse(gate.tryAcquire("start"));
        gate.release();
        assertTrue(gate.isInFlight());
        gate.markStartStarted();
        assertFalse(gate.isMonitorActive());
        gate.release();
        assertFalse(gate.isInFlight());
    }

    @Test public void userStartDoesNotQueueBehindLifecycleWorkOrStop() {
        InFlightGate gate = new InFlightGate();
        assertEquals(InFlightGate.StartAdmission.ACQUIRED, gate.tryAcquireStart());
        assertEquals(InFlightGate.StartAdmission.REJECTED, gate.tryAcquireStart());
        gate.release();
        assertTrue(gate.tryAcquire("monitor"));
        assertTrue(gate.tryQueueStop(true));
        assertEquals(InFlightGate.StartAdmission.REJECTED, gate.tryAcquireStart());
        gate.release();
        gate.markStopStarted(true);
        gate.releaseStop(true);
        assertFalse(gate.isInFlight());
    }

    @Test public void rejectedQueuedStartReleasesReservationAfterMonitorCompletes() {
        InFlightGate gate = new InFlightGate();
        assertTrue(gate.tryAcquire("monitor"));
        assertEquals(InFlightGate.StartAdmission.QUEUED_BEHIND_MONITOR, gate.tryAcquireStart());
        gate.release();
        assertTrue(gate.isInFlight());
        gate.cancelQueuedStart();
        assertFalse(gate.isInFlight());
    }
}
