package app.buddy.assistant.gt;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Deny-by-default command gate: allow-list + verified contract + explicit user confirmation + verified target. */
public final class CommandGate {
    private final Set<String> enabledOperationIds;
    public CommandGate(Set<String> enabledOperationIds) {
        this.enabledOperationIds = Collections.unmodifiableSet(new HashSet<>(enabledOperationIds));
    }
    public boolean mayExecute(String operationId, boolean contractVerified, boolean userConfirmed, boolean targetIdentityVerified) {
        return operationId != null && enabledOperationIds.contains(operationId)
                && contractVerified && userConfirmed && targetIdentityVerified;
    }
    public static CommandGate locked() { return new CommandGate(Collections.<String>emptySet()); }
}
