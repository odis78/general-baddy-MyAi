package app.buddy.assistant;

/** Keeps the base Buddy tunnel independent while treating REA as an optional integrated channel. */
final class RuntimeStartupPolicy {
    static boolean shouldEnableReaChannel(
            boolean reaEnabled, boolean reaRuntimeReady, boolean legacyReaConflict) {
        // Never keep a stale REA channel in the main profile when its runtime is
        // unavailable. The base Buddy MCP must remain independently startable.
        return reaEnabled && reaRuntimeReady && !legacyReaConflict;
    }

    private RuntimeStartupPolicy() { }

    static boolean shouldRestartForReaChannelChange(boolean processAlive,
                                                     boolean desiredReaChannel,
                                                     boolean configuredReaChannel) {
        return processAlive && desiredReaChannel != configuredReaChannel;
    }
}
