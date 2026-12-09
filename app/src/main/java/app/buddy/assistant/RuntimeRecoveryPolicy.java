package app.buddy.assistant;

/** Deterministic capped exponential backoff for independent runtime components. */
final class RuntimeRecoveryPolicy {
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

    synchronized long peekNextDelayMillis() {
        return calculateDelay(failures);
    }

    synchronized long nextDelayMillis() {
        long delay = calculateDelay(failures);
        failures++;
        return delay;
    }

    private long calculateDelay(int failureCount) {
        int shift = Math.min(failureCount, 30);
        long delay = initialDelayMs > (Long.MAX_VALUE >> shift)
                ? Long.MAX_VALUE : initialDelayMs << shift;
        return Math.min(delay, maxDelayMs);
    }

    synchronized void reset() { failures = 0; }
    synchronized int failures() { return failures; }
}
