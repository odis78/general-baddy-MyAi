package app.buddy.assistant;

/** Startup ordering rules that keep the main ChatGPT tunnel from restarting during first-run setup. */
final class RuntimeStartupPolicy {
    private RuntimeStartupPolicy() { }

    static boolean deferMainUntilReaReady(boolean reaEnabled, boolean reaRuntimeReady) {
        return reaEnabled && !reaRuntimeReady;
    }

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
