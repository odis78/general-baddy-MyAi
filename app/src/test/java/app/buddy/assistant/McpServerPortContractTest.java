package app.buddy.assistant;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class McpServerPortContractTest {
    @Test public void preservesPrimaryAndCompatibilityPorts() {
        assertEquals(8766, McpServer.PORT);
        assertEquals(8765, McpServer.COMPAT_PORT);
    }
}
