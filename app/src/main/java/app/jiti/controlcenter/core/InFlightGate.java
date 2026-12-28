package app.jiti.controlcenter.core;

/**
 * Admission gate for the single JITI lifecycle worker.
 * One normal operation may run; stop/restart work has a small bounded queue.
 * A terminal stop has a reserved slot and cannot be followed by a restart request.
 */
public final class InFlightGate {
    private static final int MAX_QUEUED_RESTARTS = 2;
    private static final int MAX_QUEUED_STOPS = MAX_QUEUED_RESTARTS + 1;
    private boolean inFlight;
    private boolean active;
    private boolean terminalStopQueued;
    private boolean terminalStopActive;
    private int queuedStops;

    public synchronized boolean tryAcquire() {
        if (inFlight) return false;
        inFlight = true;
        active = true;
        return true;
    }

    public synchronized boolean tryQueueStop(boolean terminalStop) {
        if (terminalStop) {
            if (terminalStopQueued || queuedStops >= MAX_QUEUED_STOPS) return false;
            terminalStopQueued = true;
        } else {
            if (terminalStopQueued || terminalStopActive || queuedStops >= MAX_QUEUED_RESTARTS) return false;
        }
        inFlight = true;
        queuedStops++;
        return true;
    }

    public synchronized void markStopStarted(boolean terminalStop) {
        if (queuedStops > 0) queuedStops--;
        if (terminalStop) {
            terminalStopQueued = false;
            terminalStopActive = true;
        }
        active = true;
    }

    public synchronized void release() {
        active = false;
        if (queuedStops == 0) inFlight = false;
    }

    public synchronized void releaseStop(boolean terminalStop) {
        active = false;
        if (terminalStop) terminalStopActive = false;
        if (queuedStops == 0) inFlight = false;
    }

    public synchronized void cancelQueuedStop(boolean terminalStop) {
        if (queuedStops > 0) queuedStops--;
        if (terminalStop) terminalStopQueued = false;
        if (!active && queuedStops == 0) inFlight = false;
    }

    public synchronized boolean isInFlight() {
        return inFlight;
    }

    public synchronized int queuedStops() {
        return queuedStops;
    }
}
