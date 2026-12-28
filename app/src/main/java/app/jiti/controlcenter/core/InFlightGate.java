package app.jiti.controlcenter.core;

/**
 * Process-local admission gate for the single JITI lifecycle worker.
 * One normal operation may run; one stop/restart may be queued behind it
 * to cancel it safely. Duplicate normal work and duplicate stop requests are rejected.
 */
public final class InFlightGate {
    private boolean inFlight;
    private boolean active;
    private boolean stopPending;

    public synchronized boolean tryAcquire() {
        if (inFlight) return false;
        inFlight = true;
        active = true;
        return true;
    }

    /** Reserves the only queue slot for a stop/restart that must follow active work. */
    public synchronized boolean tryQueueStop() {
        if (stopPending) return false;
        if (!inFlight) inFlight = true;
        stopPending = true;
        return true;
    }

    /** Completes normal work, retaining admission while a stop is queued. */
    public synchronized void release() {
        active = false;
        if (!stopPending) inFlight = false;
    }

    /** Completes the reserved stop/restart operation. */
    public synchronized void releaseStop() {
        stopPending = false;
        active = false;
        inFlight = false;
    }

    /** Rolls back a stop reservation if the executor rejected the queued task. */
    public synchronized void cancelQueuedStop() {
        stopPending = false;
        if (!active) inFlight = false;
    }

    public synchronized boolean isInFlight() {
        return inFlight;
    }
}
