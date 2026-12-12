package app.buddy.assistant;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

public final class BuddyDiagnosticAnalyzerTest {
    @Test public void identifiesMissingCredentialAsConfirmedCause() {
        BuddyRuntimeAdapter.Result key = new BuddyRuntimeAdapter.Result(1,
                BuddyRuntimeAdapter.Operation.BUDDY_ENV_SOURCE_AUDIT,
                "tunnel_control_plane_api_key=MISSING\nandroid_keystore_decrypt=NOT AVAILABLE",
                "", 1, -1, "", false, 1L);
        String report = BuddyDiagnosticAnalyzer.analyze(Arrays.asList(key), Collections.emptyList());
        assertTrue(report.contains("CONFIRMED | Control Plane credential is missing"));
        assertTrue(report.contains("Android Keystore"));
    }

    @Test public void doesNotTreatIntentionallySkippedChallengeAsFailure() {
        BuddyRuntimeAdapter.Result skipped = new BuddyRuntimeAdapter.Result(1,
                BuddyRuntimeAdapter.Operation.BUDDY_MCP_LISTENER_CHALLENGE,
                "SKIPPED: legacy unauthenticated 401 challenge is not treated as a health check",
                "", 2, -1, "", false, 1L);
        String report = BuddyDiagnosticAnalyzer.analyze(Arrays.asList(skipped), Collections.emptyList());
        assertFalse(report.contains("CONFIRMED |"));
        assertTrue(report.contains("No confirmed fault"));
    }

    @Test public void identifiesBlockedAndNotReadyComponentsSeparately() {
        BuddyRuntimeAdapter.Result blocked = new BuddyRuntimeAdapter.Result(1,
                BuddyRuntimeAdapter.Operation.BUDDY_TUNNEL_HEALTH,
                "buddy-tunnel status=BLOCKED pid=123 detail=Process identity mismatch",
                "", 0, -1, "", false, 1L);
        BuddyRuntimeAdapter.Result pending = new BuddyRuntimeAdapter.Result(2,
                BuddyRuntimeAdapter.Operation.BRIDGE_TUNNEL_HEALTH,
                "rea-bridge status=NOT_READY pid=234 detail=Health ready; MCP discovery incomplete",
                "", 0, -1, "", false, 1L);
        String report = BuddyDiagnosticAnalyzer.analyze(Collections.emptyList(), Arrays.asList(blocked, pending));
        assertTrue(report.contains("buddy-tunnel is BLOCKED"));
        assertTrue(report.contains("rea-bridge is running/visible but has not passed readiness"));
    }

    @Test public void redactsEvidenceBeforeIncludingItInReport() {
        BuddyRuntimeAdapter.Result key = new BuddyRuntimeAdapter.Result(1,
                BuddyRuntimeAdapter.Operation.BUDDY_MCP_AUTH_PROBE,
                "", "HTTP 401 Bearer super-secret-token", 1, -1, "", false, 1L);
        String report = BuddyDiagnosticAnalyzer.analyze(Arrays.asList(key), Collections.emptyList());
        assertTrue(report.contains("[REDACTED]"));
        assertFalse(report.contains("super-secret-token"));
    }
}
