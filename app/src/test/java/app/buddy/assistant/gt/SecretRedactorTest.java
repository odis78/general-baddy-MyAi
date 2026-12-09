package app.buddy.assistant.gt;

import org.junit.Test;
import static org.junit.Assert.*;

public class SecretRedactorTest {
    @Test public void redactsBearerAndAssignments() {
        String safe = SecretRedactor.redact("Authorization: Bearer abc123 BUDDY_TOKEN=xyz987");
        assertFalse(safe.contains("abc123"));
        assertFalse(safe.contains("xyz987"));
        assertTrue(safe.contains("[REDACTED]"));
    }
    @Test public void preservesNonSecretDiagnostics() {
        assertEquals("healthz=ok readyz=ok", SecretRedactor.redact("healthz=ok readyz=ok"));
    }
}
