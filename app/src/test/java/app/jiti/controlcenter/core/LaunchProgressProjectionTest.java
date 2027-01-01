package app.jiti.controlcenter.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public final class LaunchProgressProjectionTest {
    @Test public void oldBeginWithoutTerminalIsNotReportedAsRunning() {
        LaunchProgressProjection projection = LaunchProgressProjection.from(Arrays.asList(
                event(12, 2_000L, "rea-bridge", "START_STAGE"),
                event(11, 1_000L, "system", "START_SEQUENCE_BEGIN")),
                9_000_000L, false, 0L);

        assertNotNull(projection.begin);
        assertFalse(projection.running);
        assertEquals(0L, projection.elapsedSeconds);
        assertEquals(0L, projection.stageElapsedSeconds);
        assertNotNull(projection.currentStage);
    }

    @Test public void onlyMatchingCurrentUnifiedActionCanShowRunningTimer() {
        LaunchProgressProjection projection = LaunchProgressProjection.from(Arrays.asList(
                event(22, 3_000L, "buddy-tunnel", "START_STAGE"),
                event(21, 2_000L, "system", "START_SEQUENCE_BEGIN")),
                10_000L, true, 20L);

        assertTrue(projection.running);
        assertEquals(8L, projection.elapsedSeconds);
        assertEquals(7L, projection.stageElapsedSeconds);
    }

    @Test public void currentActionStartedAfterOldBeginDoesNotReviveThatBegin() {
        LaunchProgressProjection projection = LaunchProgressProjection.from(Arrays.asList(
                event(62, 1_000L, "rea-bridge", "START_STAGE"),
                event(61, 500L, "system", "START_SEQUENCE_BEGIN")),
                10_000L, true, 61L);

        assertFalse(projection.running);
        assertEquals(0L, projection.elapsedSeconds);
        assertEquals(0L, projection.stageElapsedSeconds);
    }

    @Test public void terminalEventFreezesElapsedTimeAndStopsStageTimer() {
        LaunchProgressProjection projection = LaunchProgressProjection.from(Arrays.asList(
                event(33, 99_000L, "system", "START_SEQUENCE_FINISHED"),
                event(32, 2_000L, "buddy-tunnel", "START_STAGE"),
                event(31, 1_000L, "system", "START_SEQUENCE_BEGIN")),
                999_000L, true, 30L);

        assertFalse(projection.running);
        assertEquals("START_SEQUENCE_FINISHED", projection.terminal.eventType);
        assertEquals(98L, projection.elapsedSeconds);
        assertEquals(0L, projection.stageElapsedSeconds);
    }

    @Test public void newerBeginCannotAttachOlderTerminalOrStage() {
        LaunchProgressProjection projection = LaunchProgressProjection.from(Arrays.asList(
                event(50, 20_000L, "system", "START_SEQUENCE_BEGIN"),
                event(42, 15_000L, "system", "START_SEQUENCE_FINISHED"),
                event(41, 12_000L, "rea-bridge", "START_STAGE"),
                event(40, 10_000L, "system", "START_SEQUENCE_BEGIN")),
                30_000L, false, 0L);

        assertEquals(50L, projection.begin.id);
        assertNull(projection.terminal);
        assertNull(projection.currentStage);
        assertFalse(projection.running);
    }

    @Test public void noEventsProducesEmptyProjection() {
        LaunchProgressProjection projection = LaunchProgressProjection.from(Collections.emptyList(),
                100_000L, true, 1L);
        assertNull(projection.begin);
        assertFalse(projection.running);
    }

    private static DiagnosticEvent event(long id, long timestamp, String component, String type) {
        return new DiagnosticEvent(id, timestamp, component, type, type);
    }
}
