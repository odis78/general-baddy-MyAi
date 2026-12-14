package app.buddy.assistant;

import org.junit.Test;

import java.io.File;
import java.io.FileWriter;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;

public final class BuddyRuntimeAdapterTest {
    @Test public void preservesOriginalCommandResultSuccessContract() {
        BuddyRuntimeAdapter.Result success = new BuddyRuntimeAdapter.Result(
                1, BuddyRuntimeAdapter.Operation.IDENTITY, "identity", "", 0, -1, "", false, 5L);
        BuddyRuntimeAdapter.Result nonZeroExit = new BuddyRuntimeAdapter.Result(
                2, BuddyRuntimeAdapter.Operation.IDENTITY, "", "not ready", 1, -1, "", false, 5L);
        BuddyRuntimeAdapter.Result internalFailure = new BuddyRuntimeAdapter.Result(
                3, BuddyRuntimeAdapter.Operation.IDENTITY, "", "", 0, 0, "adapter error", false, 5L);

        assertTrue(success.succeeded());
        assertFalse(nonZeroExit.succeeded());
        assertFalse(internalFailure.succeeded());
    }

    @Test public void boundsDiagnosticOutputAndMarksTruncation() {
        StringBuilder longOutput = new StringBuilder();
        for (int i = 0; i < BuddyRuntimeAdapter.MAX_OUTPUT_CHARS + 500; i++) longOutput.append('x');

        BuddyRuntimeAdapter.Result result = new BuddyRuntimeAdapter.Result(
                4, BuddyRuntimeAdapter.Operation.MCP_ENDPOINT_AUDIT, longOutput.toString(),
                "", 0, -1, "", false, 12L);

        assertTrue(result.truncated);
        assertTrue(result.stdout.length() <= BuddyRuntimeAdapter.MAX_OUTPUT_CHARS + 32);
        assertTrue(result.stdout.endsWith("[OUTPUT TRUNCATED]"));
    }
    @Test public void readsRecoveryEvidenceAndRedactsSecrets() throws Exception {
        File directory = Files.createTempDirectory("buddy-rea-audit").toFile();
        File log = new File(directory, "buddy-rea-source-recovery.log");
        try {
            try (FileWriter writer = new FileWriter(log)) {
                writer.write("fatal: bad object HEAD\\n");
                writer.write("API_KEY=never-export-this-value\\n");
            }

            StringBuilder output = new StringBuilder();
            int count = BuddyRuntimeAdapter.appendArtifactFiles(
                    output, directory, "buddy-rea-source-recovery.log");

            assertEquals(1, count);
            assertTrue(output.toString().contains("fatal: bad object HEAD"));
            assertFalse(output.toString().contains("never-export-this-value"));
            assertTrue(output.toString().contains("[REDACTED]"));
        } finally {
            log.delete();
            directory.delete();
        }
    }

}
