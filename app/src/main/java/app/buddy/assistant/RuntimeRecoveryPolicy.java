package app.buddy.assistant;

/** Deterministic exponential backoff with a finite retry budget for each recovery cycle. */
final class RuntimeRecoveryPolicy {
    static final int MAX_ATTEMPTS = 8;
    private final long initialDelayMs;
    private final long maxDelayMs;
    private int failures;

    RuntimeRecoveryPolicy(long initialDelayMs, long maxDelayMs) {
        if (initialDelayMs <= 0 || maxDelayMs < initialDelayMs) {
            throw new IllegalArgumentException("Invalid restart delay bounds");
        }
        this.initialDelayMs = initialDelayMs;
        this.maxDelayMs = maxDelayMs;
    }

    synchronized long nextDelayMillis() {
        if (failures >= MAX_ATTEMPTS) return maxDelayMs;
        int shift = Math.min(failures, 30);
        long delay = initialDelayMs > (Long.MAX_VALUE >> shift)
                ? Long.MAX_VALUE : initialDelayMs << shift;
        failures++;
        return Math.min(delay, maxDelayMs);
    }

    synchronized long peekNextDelayMillis() {
        if (failures >= MAX_ATTEMPTS) return maxDelayMs;
        int shift = Math.min(failures, 30);
        long delay = initialDelayMs > (Long.MAX_VALUE >> shift)
                ? Long.MAX_VALUE : initialDelayMs << shift;
        return Math.min(delay, maxDelayMs);
    }

    synchronized boolean canRetry() { return failures < MAX_ATTEMPTS; }
    synchronized boolean isExhausted() { return failures >= MAX_ATTEMPTS; }
    synchronized void reset() { failures = 0; }
    synchronized int failures() { return failures; }
}
