package app.jiti.controlcenter.core;

/**
 * Process-local admission gate for the single JITI lifecycle worker.
 * One normal operation may run. A small bounded number of stop/restart
 * operations may queue behind it so a later terminal stop can supersede a restart.
 */
public final class InFlightGate {
    private static final int MAX_QUEUED_STOPS = 2;
    private boolean inFlight;
    private boolean active;
    private int queuedStops;

    public synchronized boolean tryAcquire() {
        if (inFlight) return false;
        inFlight = true;
        active = true;
        return true;
    }

    /** Reserves a bounded queue slot for a stop/restart operation. */
    public synchronized boolean tryQueueStop() {
        if (queuedStops >= MAX_QUEUED_STOPS) return false;
        inFlight = true;
        queuedStops++;
        return true;
    }

    /** Marks a previously reserved stop as the active worker operation. */
    public synchronized void markStopStarted() {
        if (queuedStops > 0) queuedStops--;
        active = true;
    }

    /** Completes normal work, retaining admission while stop work remains queued. */
    public synchronized void release() {
        active = false;
        if (queuedStops == 0) inFlight = false;
    }

    /** Completes a stop/restart, retaining admission if another stop is queued. */
    public synchronized void releaseStop() {
        active = false;
        if (queuedStops == 0) inFlight = false;
    }

    /** Rolls back the most recently reserved stop if the executor rejected it. */
    public synchronized void cancelQueuedStop() {
        if (queuedStops > 0) queuedStops--;
        if (!active && queuedStops == 0) inFlight = false;
    }

    public synchronized boolean isInFlight() {
        return inFlight;
    }

    public synchronized int queuedStops() {
        return queuedStops;
    }
}
