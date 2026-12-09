package app.buddy.assistant.gt;

import org.junit.Test;
import java.util.Collections;
import static org.junit.Assert.*;

public class CommandGateTest {
    @Test public void lockedByDefault() {
        assertFalse(CommandGate.locked().mayExecute("start",true,true,true));
    }
    @Test public void requiresEverySafetyCondition() {
        CommandGate g = new CommandGate(Collections.singleton("start"));
        assertTrue(g.mayExecute("start",true,true,true));
        assertFalse(g.mayExecute("start",false,true,true));
        assertFalse(g.mayExecute("start",true,false,true));
        assertFalse(g.mayExecute("start",true,true,false));
        assertFalse(g.mayExecute("stop",true,true,true));
    }
}
