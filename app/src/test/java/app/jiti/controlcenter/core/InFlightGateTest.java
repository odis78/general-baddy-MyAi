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
        assertTrue(gate.tryQueueStop());
        assertFalse(gate.tryAcquire());
        gate.release();
        assertTrue(gate.isInFlight());
        gate.markStopStarted();
        gate.releaseStop();
        assertFalse(gate.isInFlight());
        assertTrue(gate.tryAcquire());
    }

    @Test public void laterStopCanSupersedeAnEarlierQueuedRestart() {
        InFlightGate gate = new InFlightGate();
        assertTrue(gate.tryAcquire());
        assertTrue(gate.tryQueueStop());
        assertTrue(gate.tryQueueStop());
        assertFalse(gate.tryQueueStop());
        gate.release();
        assertTrue(gate.isInFlight());
        gate.markStopStarted();
        gate.releaseStop();
        assertTrue(gate.isInFlight());
        gate.markStopStarted();
        gate.releaseStop();
        assertFalse(gate.isInFlight());
    }

    @Test public void stopCanAcquireIdleGateAndReleaseIt() {
        InFlightGate gate = new InFlightGate();
        assertTrue(gate.tryQueueStop());
        assertFalse(gate.tryAcquire());
        gate.markStopStarted();
        gate.releaseStop();
        assertFalse(gate.isInFlight());
    }

    @Test public void rejectedStopReservationCanBeRolledBackWithoutReleasingActiveWork() {
        InFlightGate gate = new InFlightGate();
        assertTrue(gate.tryAcquire());
        assertTrue(gate.tryQueueStop());
        gate.cancelQueuedStop();
        assertTrue(gate.isInFlight());
        gate.release();
        assertFalse(gate.isInFlight());
    }
}
