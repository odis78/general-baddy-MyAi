package app.jiti.controlcenter.core;

import java.util.List;

/** Pure projection of one unified-start journal sequence for truthful UI status. */
public final class LaunchProgressProjection {
    public final DiagnosticEvent begin;
    public final DiagnosticEvent currentStage;
    public final DiagnosticEvent terminal;
    public final DiagnosticEvent lastFailure;
    public final boolean running;
    public final long elapsedSeconds;
    public final long stageElapsedSeconds;

    private LaunchProgressProjection(DiagnosticEvent begin, DiagnosticEvent currentStage,
                                     DiagnosticEvent terminal, DiagnosticEvent lastFailure,
                                     boolean running, long elapsedSeconds, long stageElapsedSeconds) {
        this.begin = begin;
        this.currentStage = currentStage;
        this.terminal = terminal;
        this.lastFailure = lastFailure;
        this.running = running;
        this.elapsedSeconds = elapsedSeconds;
        this.stageElapsedSeconds = stageElapsedSeconds;
    }

    public static LaunchProgressProjection from(List<DiagnosticEvent> events, long nowEpochMillis,
                                                boolean operationInFlight, long operationStartEventId) {
        DiagnosticEvent begin = null;
        if (events != null) {
            for (DiagnosticEvent event : events) {
                if (event != null && "system".equals(event.componentId)
                        && "START_SEQUENCE_BEGIN".equals(event.eventType)
                        && (begin == null || event.id > begin.id)) {
                    begin = event;
                }
            }
        }
        if (begin == null) return new LaunchProgressProjection(null, null, null, null, false, 0L, 0L);

        DiagnosticEvent terminal = null;
        if (events != null) {
            for (DiagnosticEvent event : events) {
                if (event == null || event.id <= begin.id || !isTerminal(event.eventType)) continue;
                if (terminal == null || event.id < terminal.id) terminal = event;
            }
        }

        DiagnosticEvent currentStage = null;
        DiagnosticEvent lastFailure = null;
        if (events != null) {
            for (DiagnosticEvent event : events) {
                if (event == null || event.id <= begin.id
                        || (terminal != null && event.id >= terminal.id)) continue;
                if ("START_STAGE".equals(event.eventType)
                        && (currentStage == null || event.id > currentStage.id)) currentStage = event;
                if (isFailure(event.eventType)
                        && (lastFailure == null || event.id > lastFailure.id)) lastFailure = event;
            }
        }

        boolean belongsToCurrentAction = operationInFlight && begin.id > operationStartEventId;
        boolean running = terminal == null && belongsToCurrentAction;
        long elapsed = terminal != null ? secondsBetween(begin.timestampEpochMillis, terminal.timestampEpochMillis)
                : running ? secondsBetween(begin.timestampEpochMillis, nowEpochMillis) : 0L;
        long stageElapsed = running && currentStage != null
                ? secondsBetween(currentStage.timestampEpochMillis, nowEpochMillis) : 0L;
        return new LaunchProgressProjection(begin, currentStage, terminal, lastFailure,
                running, elapsed, stageElapsed);
    }

    private static boolean isTerminal(String type) {
        return "START_SEQUENCE_FINISHED".equals(type)
                || "START_SEQUENCE_FAILED".equals(type)
                || "START_SEQUENCE_CANCELLED".equals(type);
    }

    private static boolean isFailure(String type) {
        return "ERROR".equals(type) || "BLOCKED".equals(type) || "NOT_READY".equals(type)
                || "UNAVAILABLE".equals(type) || "READINESS_TIMEOUT".equals(type)
                || "HELPER_RUNTIME_FAILED".equals(type) || "DEPENDENCY_BLOCKED".equals(type);
    }

    private static long secondsBetween(long start, long end) {
        return Math.max(0L, end - start) / 1000L;
    }
}
