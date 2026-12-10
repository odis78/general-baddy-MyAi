package app.buddy.assistant;

/** Startup ordering rules that keep the main ChatGPT tunnel from restarting during first-run setup. */
final class RuntimeStartupPolicy {
    static boolean deferMainUntilReaReady(
            boolean reaEnabled, boolean reaRuntimeReady, boolean legacyReaConflict) {
        // REA is an optional channel inside Buddy, never a prerequisite for the main Buddy tunnel.
        return false;
    }

    private RuntimeStartupPolicy() { }

    static boolean shouldRestartForReaChannelChange(boolean processAlive,
                                                     boolean desiredReaChannel,
                                                     boolean configuredReaChannel) {
        return processAlive && desiredReaChannel != configuredReaChannel;
    }

}
