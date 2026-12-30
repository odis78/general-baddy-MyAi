package app.jiti.controlcenter.core;

/**
 * Admission gate for the single JITI lifecycle worker.
 * One normal operation may run; stop/restart work has a bounded queue.
 * A user start may supersede a monitor cycle, and a terminal stop has priority.
 */
public final class InFlightGate {
    public enum StartAdmission { ACQUIRED, QUEUED_BEHIND_MONITOR, REJECTED }

    private static final int MAX_QUEUED_RESTARTS = 2;
    private static final int MAX_QUEUED_STOPS = MAX_QUEUED_RESTARTS + 1;
    private boolean inFlight;
    private boolean active;
    private boolean queuedStart;
    private boolean terminalStopQueued;
    private boolean terminalStopActive;
    private int queuedStops;
    private String activeKind;

    public synchronized boolean tryAcquire() {
        return tryAcquire("operation");
    }

    public synchronized boolean tryAcquire(String kind) {
        if (inFlight) return false;
        inFlight = true;
        active = true;
        activeKind = kind;
        return true;
    }

    /** Atomically acquires an idle worker or queues a user start behind monitor-only work. */
    public synchronized StartAdmission tryAcquireStart() {
        if (!inFlight) {
            inFlight = true;
            active = true;
            activeKind = "start";
            return StartAdmission.ACQUIRED;
        }
        if (!active || !"monitor".equals(activeKind) || queuedStart || queuedStops > 0) {
            return StartAdmission.REJECTED;
        }
        queuedStart = true;
        return StartAdmission.QUEUED_BEHIND_MONITOR;
    }

    public synchronized boolean isMonitorActive() {
        return active && "monitor".equals(activeKind);
    }

    public synchronized void markStartStarted() {
        queuedStart = false;
        active = true;
        activeKind = "start";
    }

    public synchronized void cancelQueuedStart() {
        queuedStart = false;
        if (!active && queuedStops == 0) inFlight = false;
    }

    public synchronized boolean tryQueueStop(boolean terminalStop) {
        if (terminalStop) {
            if (terminalStopQueued || terminalStopActive || queuedStops >= MAX_QUEUED_STOPS) return false;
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
        activeKind = "stop";
    }

    public synchronized void release() {
        active = false;
        activeKind = null;
        if (queuedStops == 0 && !queuedStart) inFlight = false;
    }

    public synchronized void releaseStop(boolean terminalStop) {
        active = false;
        activeKind = null;
        if (terminalStop) terminalStopActive = false;
        if (queuedStops == 0 && !queuedStart) inFlight = false;
    }

    public synchronized void cancelQueuedStop(boolean terminalStop) {
        if (queuedStops > 0) queuedStops--;
        if (terminalStop) terminalStopQueued = false;
        if (!active && queuedStops == 0 && !queuedStart) inFlight = false;
    }

    public synchronized boolean isInFlight() {
        return inFlight;
    }

    public synchronized int queuedStops() {
        return queuedStops;
    }
}
