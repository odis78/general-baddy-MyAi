package app.buddy.assistant;

/** Startup ordering rules that keep the main ChatGPT tunnel from restarting during first-run setup. */
final class RuntimeStartupPolicy {
    static boolean deferMainUntilReaReady(
            boolean reaEnabled, boolean reaRuntimeReady, boolean legacyReaConflict) {
        return reaEnabled && (legacyReaConflict || !reaRuntimeReady);
    }

    private RuntimeStartupPolicy() { }

    static boolean shouldRestartForReaChannelChange(boolean processAlive,
                                                     boolean desiredReaChannel,
                                                     boolean configuredReaChannel) {
        return processAlive && desiredReaChannel != configuredReaChannel;
    }

    static boolean shouldRestartMainToEnableRea(boolean desiredReaChannel,
                                                 boolean configuredReaChannel) {
        return desiredReaChannel && !configuredReaChannel;
    }
}
