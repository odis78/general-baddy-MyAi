package app.jiti.controlcenter.service;

/**
 * Rejects callbacks posted by a previous foreground-monitoring session.
 * Access is confined to MonitorService's main thread.
 */
final class MonitorSession {
    private long generation;
    private boolean active;

    long begin() {
        generation++;
        active = true;
        return generation;
    }

    void invalidate() {
        generation++;
        active = false;
    }

    boolean runIfCurrent(long token, Runnable action) {
        if (!active || generation != token) return false;
        action.run();
        return true;
    }
}
