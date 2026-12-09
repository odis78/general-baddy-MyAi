package app.buddy.assistant.gt;

import org.junit.Test;
import static org.junit.Assert.*;

public class TunnelProfileIdentityTest {
    @Test public void matchesExactInternalProfile() {
        String exe = "/data/user/0/app.buddy.assistant.internal/files/runtime/bin/tunnel-client";
        String cfg = "/data/user/0/app.buddy.assistant.internal/files/runtime/bridge/profile.yaml";
        String cmd = "tunnel-client\u0000run\u0000--config\u0000" + cfg + "\u0000";
        assertTrue(TunnelProfileIdentity.matches(exe,cmd,exe,cfg,"--config"));
    }
    @Test public void rejectsWrongProfileAndDeletedExecutable() {
        String exe = "/data/user/0/app.buddy.assistant.internal/files/runtime/bin/tunnel-client";
        String cfg = "/data/user/0/app.buddy.assistant.internal/files/runtime/bridge/profile.yaml";
        String cmd = "tunnel-client\u0000run\u0000--config\u0000/other/profile.yaml\u0000";
        assertFalse(TunnelProfileIdentity.matches(exe,cmd,exe,cfg,"--config"));
        assertFalse(TunnelProfileIdentity.matches(exe+" (deleted)",cmd,exe,cfg,"--config"));
    }
}
