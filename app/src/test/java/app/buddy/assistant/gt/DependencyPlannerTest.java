package app.buddy.assistant.gt;

import org.junit.Test;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

public class DependencyPlannerTest {
    @Test public void startupAndShutdownRespectDependencies() {
        ComponentRegistry r = ComponentRegistry.internalBuddyTopology();
        Set<String> selected = new LinkedHashSet<>(Arrays.asList("profile-buddy","buddy-mcp","buddy-service","buddy-app","android","tunnel-client-binary","remote-buddy","control-plane"));
        List<String> start = DependencyPlanner.startupOrder(r, selected);
        assertTrue(start.indexOf("android") < start.indexOf("buddy-app"));
        assertTrue(start.indexOf("buddy-mcp") < start.indexOf("profile-buddy"));
        List<String> stop = DependencyPlanner.shutdownOrder(r, selected);
        assertEquals(start.size(), stop.size());
        assertEquals(start.get(0), stop.get(stop.size()-1));
    }
    @Test public void restartPlanContainsOnlyRootAndDownstream() {
        ComponentRegistry r = ComponentRegistry.internalBuddyTopology();
        DependencyPlanner.RestartPlan p = DependencyPlanner.restartPlan(r, java.util.Collections.singleton("buddy-mcp"));
        assertTrue(p.affectedComponents.contains("profile-buddy"));
        assertFalse(p.affectedComponents.contains("profile-bridge"));
        assertFalse(p.affectedComponents.contains("android"));
    }
}
