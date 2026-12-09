package app.buddy.assistant;

/**
 * Startup ordering rules. REA is optional to the main Buddy route:
 * its installer or a legacy REA listener must never prevent Buddy MCP from starting.
 */
final class RuntimeStartupPolicy {
    static boolean deferMainUntilReaReady(
            boolean reaEnabled, boolean reaRuntimeReady, boolean legacyReaConflict) {
        // REA is a channel inside Buddy, but it is not a prerequisite for the main tunnel.
        // The caller starts Buddy first and retries optional REA setup independently.
        return false;
    }

    private RuntimeStartupPolicy() { }

    static boolean shouldRestartForReaChannelChange(boolean processAlive,
                                                     boolean desiredReaChannel,
                                                     boolean configuredReaChannel) {
        return processAlive && desiredReaChannel != configuredReaChannel;
    }
}
