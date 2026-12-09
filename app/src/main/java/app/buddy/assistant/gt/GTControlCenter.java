package app.buddy.assistant.gt;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * GT Control Center's single policy owner, hosted by Buddy's foreground runtime service.
 * Platform-specific process execution is injected by the Buddy-native driver layer.
 */
public final class GTControlCenter {
    private final ComponentRegistry registry;
    private final RecoveryPolicy recoveryPolicy;
    private final Map<String, CircuitBreaker> breakers = new LinkedHashMap<>();

    public GTControlCenter(ComponentRegistry registry) {
        this(registry, new RecoveryPolicy(3, 1000L, 60000L), 3, 60000L);
    }

    public GTControlCenter(ComponentRegistry registry, RecoveryPolicy recoveryPolicy,
                           int breakerThreshold, long breakerCooldownMillis) {
        if (registry == null || recoveryPolicy == null) throw new IllegalArgumentException("registry and recovery policy required");
        this.registry = registry;
        this.recoveryPolicy = recoveryPolicy;
        for (ComponentSpec spec : registry.all()) {
            breakers.put(spec.id, new CircuitBreaker(breakerThreshold, breakerCooldownMillis));
        }
    }

    public ComponentRegistry registry() { return registry; }
    public List<String> startupOrder(Set<String> selected) { return DependencyPlanner.startupOrder(registry, selected); }
    public List<String> shutdownOrder(Set<String> selected) { return DependencyPlanner.shutdownOrder(registry, selected); }
    public DependencyPlanner.RestartPlan restartPlan(Set<String> roots) { return DependencyPlanner.restartPlan(registry, roots); }

    public synchronized RecoveryPolicy.Decision onFailure(String componentId, RecoveryPolicy.ErrorClass error,
                                                           int attemptsAlreadyMade, String signature, long nowMillis) {
        CircuitBreaker breaker = requireBreaker(componentId);
        breaker.recordFailure(signature, nowMillis);
        RecoveryPolicy.Decision decision = recoveryPolicy.decide(error, attemptsAlreadyMade);
        if (!decision.retry || breaker.state() == CircuitBreaker.State.OPEN)
            return new RecoveryPolicy.Decision(false, true, 0);
        return decision;
    }

    public synchronized boolean mayAttempt(String componentId, long nowMillis) {
        return requireBreaker(componentId).mayProbe(nowMillis);
    }

    public synchronized void onSuccess(String componentId) { requireBreaker(componentId).recordSuccess(); }
    public synchronized CircuitBreaker.State breakerState(String componentId) { return requireBreaker(componentId).state(); }
    public CommandGate lockedCommandGate() { return CommandGate.locked(); }

    private CircuitBreaker requireBreaker(String componentId) {
        CircuitBreaker breaker = breakers.get(componentId);
        if (breaker == null) throw new IllegalArgumentException("unknown component: " + componentId);
        return breaker;
    }
}
