package app.buddy.assistant;

/** Keeps the base Buddy tunnel independent while treating REA as an optional integrated channel. */
final class RuntimeStartupPolicy {
    static boolean shouldEnableReaChannel(
            boolean reaEnabled, boolean reaRuntimeReady, boolean legacyReaConflict) {
        return reaEnabled && reaRuntimeReady && !legacyReaConflict;
    }

    private RuntimeStartupPolicy() { }

    static boolean shouldRestartForReaChannelChange(boolean processAlive,
                                                     boolean desiredReaChannel,
                                                     boolean configuredReaChannel) {
        return processAlive && desiredReaChannel != configuredReaChannel;
    }
}
